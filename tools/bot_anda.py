#!/usr/bin/env python3
"""Bots que ANDAM, para o servidor de TESTE local (1.7.10 + FML, offline-mode).

SO conecta em 127.0.0.1. Varios bots no mesmo processo, cada um com seu nome.
Serve para o servidor carregar chunks (quem anda leva o raio de visao junto) e para
manter chunks carregados (bot parado).

Exemplos:
  # 3 bots andando em linha (vai e volta) por 120 s, a 8 blocos/s
  bot_anda.py --porta 25565 --prefixo Andarilho --n 3 --rota linha --tamanho 600 --tempo 120 --log bots.log
  # 1 bot parado em (1000, 1000) depois de ser teleportado pelo console
  bot_anda.py --nomes CargaA --rota parado --tempo 0 --log bots.log
  # bots em posicoes diferentes: --centros 0,0;5000,0;0,5000  (um centro por bot, na ordem)

Rotas: parado | linha (vai e volta no eixo X) | circuito (quadrado fechado) | anel (idem, mas gira
lentamente em torno do centro). O bot parte da posicao que o servidor lhe deu (ou do centro, se
--centros for dado: ai ele manda a propria posicao e o servidor aceita; use /tp no console para
mover o bot de forma garantida).
--tempo 0 = ate receber a linha SAIR no arquivo --cmds ou ate o processo morrer.

MODO BAU (so para o servidor de teste; o bot tem de estar em CRIATIVO e perto do bau, com `gamemode 1 <bot>` e `tp <bot> x y z`
dados pelo console do servidor): abre um bau com o botao direito, espera N ticks, fecha a janela e depois quebra o bau.
  - por linha no arquivo --cmds:   BAU <nome-do-bot|*> <x> <y> <z> [ticks [aberturas]]
  - ou automatico:                 --rota bau --bau x,y,z[;x,y,z...] --bau-ticks 40 [--bau-aberturas 1] [--bau-atraso 5]
Pacotes (protocolo 1.7.10 = 5). Layout do jogo puro lido no codigo descompilado (eclipse/Clean do fork); layout do
servidor do Hoshiestar lido no bytecode dos mods dele (jars em mods/ e RFB_CLASS_DUMP da copia de teste):
  C08 Player Block Placement (0x08): int x, Y, int z, ubyte face, SLOT, ubyte cursor x/y/z (x16)
  C07 Player Digging (0x07): ubyte status, int x, Y, int z, ubyte face (status 0 = comecou, 2 = terminou)
  C0D Close Window (0x0D): byte id da janela (o id vem do S2D Open Window, 0x2D, enviado pelo servidor)
  S23 Block Change (0x23, so leitura): confirma que o bloco virou ar
  Puro:       Y = ubyte; SLOT = short id (-1 = vazio) [+ byte quantidade, short dano, NBT se nao vazio]; S23 = int x, ubyte y,
              int z, varint id, ubyte meta.
  Hoshiestar: com o mod 'akashicbellow' (MixinC08..._SignedY, MixinC07..._SignedY) Y = short COM SINAL; com o mod 'endlessids'
              (PacketBuffer.func_150788_a/func_150791_c) o id do item no SLOT e int (vazio = int -1); com 'chunkapi'+'endlessids' o
              S23 = long (x 26 bits, y 12 bits com sinal, z 26 bits) + int N + N x (string gerenciador + dado: endlessids:blockid = int,
              endlessids:metadata = ushort). Mandar o formato puro la derruba a conexao (IndexOutOfBounds na leitura do C08:
              "DecoderException ... An internal error occured").
  --protocolo auto (padrao) liga cada variante se o ping do servidor lista o mod; puro e modificado forcam.
Em criativo o status 0 ja quebra o bloco; o status 2 vai logo depois, como o cliente de sobrevivencia faria (nao faz mal). O
resultado de cada etapa e conferido pelo que o servidor devolve (S2D abriu a janela; S23 com id 0 no lugar do bau) e sai no
log como 'BAU ok ...' ou 'BAU FALHA: ...'; nenhuma etapa e dada como feita so por ter sido enviada.
Toda linha do --cmds que nao seja SAIR nem BAU vira chat do bot.
Cada linha nova do --cmds que nao seja SAIR vira mensagem de chat do bot (ex.: "/hoshie status").
A lista de mods e descoberta sozinha pelo "ping" do servidor (--modlist so como reserva).
"""
import argparse
import json
import math
import os
import socket
import struct
import sys
import threading
import time

LOCK_LOG = threading.Lock()


def varint(n):
    out = b""
    n &= 0xFFFFFFFF
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out += bytes([b | 0x80])
        else:
            return out + bytes([b])


def string(s):
    b = s.encode("utf-8")
    return varint(len(b)) + b


class Buf:
    def __init__(self, data):
        self.d = data
        self.i = 0

    def byte(self):
        v = self.d[self.i]
        self.i += 1
        return v

    def varint(self):
        n = 0
        s = 0
        while True:
            b = self.byte()
            n |= (b & 0x7F) << s
            s += 7
            if not b & 0x80:
                break
        if n & 0x80000000:
            n -= 1 << 32
        return n

    def string(self):
        n = self.varint()
        v = self.d[self.i:self.i + n].decode("utf-8", "replace")
        self.i += n
        return v

    def unpack(self, fmt):
        v = struct.unpack_from(fmt, self.d, self.i)
        self.i += struct.calcsize(fmt)
        return v

    def rest(self):
        return self.d[self.i:]


def parse_baus(texto):
    """'x,y,z;x,y,z' -> [(x, y, z)]"""
    out = []
    for c in [t for t in (texto or "").split(";") if t.strip()]:
        x, y, z = c.split(",")
        out.append((int(x), int(y), int(z)))
    return out


def conectar(porta):
    # trava de seguranca: so a propria maquina
    return socket.create_connection(("127.0.0.1", porta), timeout=60)


def ler_modlist_arquivo(caminho):
    mods = []
    if caminho and os.path.exists(caminho):
        for line in open(caminho):
            p = line.strip().split(" ", 1)
            if len(p) == 2:
                mods.append((p[0], p[1]))
    return mods


def descobrir_modlist(porta):
    """Pergunta ao servidor (ping de lista de servidores) quais mods ele tem."""
    s = conectar(porta)
    try:
        def send(pid, payload=b""):
            body = varint(pid) + payload
            s.sendall(varint(len(body)) + body)

        send(0x00, varint(5) + string("127.0.0.1") + struct.pack(">H", porta) + varint(1))
        send(0x00)
        n = 0
        sh = 0
        while True:
            b = s.recv(1)[0]
            n |= (b & 0x7F) << sh
            sh += 7
            if not b & 0x80:
                break
        data = b""
        while len(data) < n:
            c = s.recv(n - len(data))
            if not c:
                break
            data += c
        b = Buf(data)
        b.varint()
        j = json.loads(b.string())
        ml = j.get("modinfo", {}).get("modList", [])
        return [(m["modid"], m["version"]) for m in ml]
    finally:
        s.close()


def log(nome, logf, *a):
    with LOCK_LOG:
        logf.write(time.strftime("%H:%M:%S ") + "[" + nome + "] " + " ".join(str(x) for x in a) + "\n")
        logf.flush()


# ---------------------------------------------------------------- pacotes do modo bau (funcoes puras; testadas em test_bot_anda_bau.py)
ID_C07_ESCAVAR, ID_C08_COLOCAR, ID_C0D_FECHAR = 0x07, 0x08, 0x0D
ID_S01_ENTROU, ID_S23_BLOCO, ID_S2B_ESTADO, ID_S2D_ABRIR, ID_S2E_FECHAR = 0x01, 0x23, 0x2B, 0x2D, 0x2E


def _confere_y(y, y_curto):
    lim = (-32768, 32767) if y_curto else (0, 255)
    if not lim[0] <= y <= lim[1]:
        raise ValueError("y %d fora de %d..%d (%s)" % (y, lim[0], lim[1], "short com sinal, AkashicBellow" if y_curto else "ubyte no protocolo 1.7.10 puro; com o AkashicBellow use --protocolo modificado"))


def pacote_colocar_bloco(x, y, z, face=1, cursor=(8, 8, 8), y_curto=False, item_int=False):
    """C08 (id 0x08) com a mao vazia: int x, Y, int z, ubyte face, SLOT vazio, ubyte cursor x/y/z (x16, 0..16).
    Y = ubyte (puro) ou short com sinal (y_curto: AkashicBellow, MixinC08PacketPlayerBlockPlacement_SignedY).
    SLOT vazio = short -1 (puro) ou int -1 (item_int: EndlessIDs, PacketBuffer.func_150788_a escreve o id do item como int)."""
    _confere_y(y, y_curto)
    fmt = ">i" + ("h" if y_curto else "B") + "iB" + ("i" if item_int else "h") + "BBB"
    return struct.pack(fmt, x, y, z, face, -1, *cursor)


def pacote_escavar(status, x, y, z, face=1, y_curto=False):
    """C07 (id 0x07): ubyte status, int x, Y, int z, ubyte face (Y como no C08)."""
    _confere_y(y, y_curto)
    return struct.pack(">BihiB" if y_curto else ">BiBiB", status, x, y, z, face)


def pacote_fechar_janela(janela):
    """C0D (id 0x0D): byte id da janela (o jogo le readByte; 0..255 empacotado como ubyte tem os mesmos bits)."""
    return struct.pack(">B", janela & 0xFF)


def ler_abrir_janela(dados):
    """S2D (0x2D): ubyte id, ubyte tipo, string titulo, ubyte slots, bool usa titulo, [int entidade se tipo 11]. -> dict"""
    b = Buf(dados)
    (jid, tipo) = b.unpack(">BB")
    titulo = b.string()
    (slots, usa) = b.unpack(">B?")
    return {"id": jid, "tipo": tipo, "titulo": titulo, "slots": slots}


def _s64(v):
    v &= (1 << 64) - 1
    return v - (1 << 64) if v >= 1 << 63 else v


def ler_bloco_mudou(dados, chunkapi=False):
    """S23 (0x23) -> (x, y, z, id do bloco, meta).
    Puro: int x, ubyte y, int z, varint id, ubyte meta.
    ChunkAPI + EndlessIDs: long (x << 38 | (y & 4095) << 26 | z & 0x3FFFFFF; x e z 26 bits e y 12 bits, com sinal), int N, e N vezes
    (string gerenciador, dado): '...blockid' endlessids = int, vanilla = ushort; '...metadata' endlessids = ushort, vanilla = ubyte.
    Gerenciador desconhecido -> ValueError (nao adivinho o tamanho)."""
    b = Buf(dados)
    if not chunkapi:
        x, y, z = b.unpack(">iBi")
        bid = b.varint()
        (meta,) = b.unpack(">B")
        return x, y, z, bid, meta
    (pos,) = b.unpack(">q")
    x = pos >> 38
    y = _s64(pos << 26) >> 52
    z = _s64(pos << 38) >> 38
    (n,) = b.unpack(">i")
    bid = meta = None
    for _ in range(n):
        nome = b.string()
        endless = "endlessids" in nome
        if nome.endswith("blockid"):
            (bid,) = b.unpack(">i" if endless else ">H")
        elif nome.endswith("metadata"):
            (meta,) = b.unpack(">H" if endless else ">B")
        else:
            raise ValueError("S23 com gerenciador desconhecido '%s'" % nome)
    return x, y, z, bid, meta


def ler_entrou(dados):
    """S01 (0x01): int id da entidade, ubyte modo de jogo (bit 8 = hardcore). -> modo de jogo (0 sobrev., 1 criativo, 2 aventura)"""
    (eid, gm) = struct.unpack_from(">iB", dados, 0)
    return gm & 7


def ler_estado_do_jogo(dados):
    """S2B (0x2B): ubyte motivo, float valor. -> (motivo, valor); motivo 3 = mudou o modo de jogo."""
    return struct.unpack_from(">Bf", dados, 0)


def dentro_do_alcance(pos_pes, x, y, z, alcance=5.0):
    """Mesma conta do servidor (Crucible: olho do jogador ate o canto i,j,k do bloco; limite (alcance+1)^2; criativo = 5)."""
    px, py, pz = pos_pes
    return (px - x) ** 2 + (py + 1.62 - y) ** 2 + (pz - z) ** 2 <= (alcance + 1) ** 2


class CicloBau:
    """Maquina de estados do ciclo abrir -> esperar N ticks -> fechar -> quebrar. Sem rede: `passo(bot)` e chamado uma vez
    por tick (20 Hz) pelo ticker do bot e usa bot.enviar_pacote(id, dados). Termina em self.fase == 'fim' com
    self.ok True/False e self.motivo."""
    LIMITE_JANELA = 100     # ticks esperando o S2D depois do clique (5 s)
    LIMITE_BLOCO = 60       # ticks esperando o S23 de ar depois de escavar (3 s)

    def __init__(self, x, y, z, ticks=40, aberturas=1):
        self.x, self.y, self.z, self.ticks, self.aberturas = x, y, z, ticks, aberturas
        self.fase, self.cont, self.feitas = "abrir", 0, 0
        self.janela = None
        self.ok, self.motivo = None, ""
        self.t_abriu = None
        self.log = []

    def _falha(self, motivo):
        self.fase, self.ok, self.motivo = "fim", False, motivo

    def passo(self, bot):
        self.cont += 1
        f = self.fase
        if f == "abrir":
            bot.enviar_pacote(ID_C08_COLOCAR, pacote_colocar_bloco(self.x, self.y, self.z, y_curto=bot.y_curto, item_int=bot.item_int))
            self.log.append("clique direito em %d,%d,%d" % (self.x, self.y, self.z))
            self.fase, self.cont = "esperar_janela", 0
        elif f == "esperar_janela":
            j = bot.janela_aberta
            if j is not None:
                self.janela = j
                self.fase, self.cont = "aberta", 0
                self.t_abriu = time.time()
                self.log.append("janela %d aberta (tipo %d, '%s', %d slots)" % (j["id"], j["tipo"], j["titulo"], j["slots"]))
            elif self.cont > self.LIMITE_JANELA:
                self._falha("o servidor nao abriu janela em %d ticks (clique cancelado, bau longe, sem permissao ou nao e bau)" % self.LIMITE_JANELA)
        elif f == "aberta":
            if self.cont >= self.ticks:
                bot.enviar_pacote(ID_C0D_FECHAR, pacote_fechar_janela(self.janela["id"]))
                bot.janela_aberta = None
                self.feitas += 1
                self.log.append("janela %d fechada depois de %d ticks (%.2f s)" % (self.janela["id"], self.cont, time.time() - self.t_abriu))
                self.fase, self.cont = "fechada", 0
        elif f == "fechada":
            if self.cont >= 2:
                self.fase, self.cont = ("abrir" if self.feitas < self.aberturas else "quebrar"), 0
        elif f == "quebrar":
            bot.mudancas.pop((self.x, self.y, self.z), None)
            bot.enviar_pacote(ID_C07_ESCAVAR, pacote_escavar(0, self.x, self.y, self.z, y_curto=bot.y_curto))
            self.fase, self.cont = "quebrar2", 0
        elif f == "quebrar2":
            if self.cont >= 2:
                bot.enviar_pacote(ID_C07_ESCAVAR, pacote_escavar(2, self.x, self.y, self.z, y_curto=bot.y_curto))
                self.log.append("escavar status 0 e 2 enviados")
                self.fase, self.cont = "esperar_bloco", 0
        elif f == "esperar_bloco":
            ch = bot.mudancas.get((self.x, self.y, self.z))
            if ch is not None and ch[0] == 0:
                self.log.append("S23: bloco virou ar")
                self.fase, self.ok = "fim", True
            elif self.cont > self.LIMITE_BLOCO:
                self._falha("o servidor nao mandou 'bloco virou ar' para %d,%d,%d em %d ticks (quebra cancelada?)" % (self.x, self.y, self.z, self.LIMITE_BLOCO))


class Bot(threading.Thread):
    def __init__(self, nome, args, mods, centro, indice, logf, parar):
        super().__init__(daemon=True, name="bot-" + nome)
        self.nome, self.args, self.mods, self.centro, self.indice = nome, args, mods, centro, indice
        self.logf, self.parar_evt = logf, parar
        self.sock = None
        self.lock = threading.Lock()
        self.joined = False
        self.pos = None  # (x, pes_y, z)
        self.chunks_recebidos = 0
        self.pacotes_pos_enviados = 0
        self.fim = False
        self.erro = None
        self.t_ini = None
        self.t_conn = time.time()
        self.gamemode = None        # 0 sobrevivencia, 1 criativo (S01 ao entrar e S2B motivo 3 depois)
        self.janela_aberta = None   # dict do S2D, ou None
        self.mudancas = {}          # (x, y, z) -> (id do bloco, meta) do ultimo S23 recebido
        self.s23_avisou = False
        self.bau = None             # CicloBau em andamento
        self.bau_pendente = None    # (x, y, z, ticks, aberturas) para comecar quando estiver em criativo
        self.bau_espera_ate = 0
        self.baus_resultado = []    # [(ok, motivo)] de cada ciclo terminado
        modids = {m[0].lower() for m in mods}
        pr = getattr(args, "protocolo", "auto")
        auto = pr == "auto"
        self.y_curto = pr == "modificado" or (auto and "akashicbellow" in modids)      # Y do C07/C08 como short com sinal
        self.item_int = pr == "modificado" or (auto and "endlessids" in modids)        # id do item do slot como int
        self.s23_chunkapi = pr == "modificado" or (auto and "chunkapi" in modids)      # S23 no formato do ChunkAPI

    def L(self, *a):
        log(self.nome, self.logf, *a)

    def send(self, pid, payload=b""):
        body = varint(pid) + payload
        with self.lock:
            self.sock.sendall(varint(len(body)) + body)

    def recv_exact(self, n):
        out = b""
        while len(out) < n:
            c = self.sock.recv(n - len(out))
            if not c:
                raise EOFError("conexao fechada")
            out += c
        return out

    def recv_packet(self):
        n = 0
        s = 0
        while True:
            b = self.recv_exact(1)[0]
            n |= (b & 0x7F) << s
            s += 7
            if not b & 0x80:
                break
        b = Buf(self.recv_exact(n))
        return b.varint(), b

    def enviar_pacote(self, pid, dados):
        self.send(pid, dados)

    def iniciar_bau(self, x, y, z, ticks, aberturas):
        """Pede o ciclo do bau; ele comeca no proximo tick em que o bot estiver em criativo e perto do bau."""
        self.bau_pendente = (x, y, z, ticks, aberturas)
        self.bau_espera_ate = time.time() + self.args.bau_espera_criativo
        self.L("BAU pedido: %d,%d,%d, %d ticks de janela aberta, %d abertura(s)" % (x, y, z, ticks, aberturas))

    def comando_bau(self, line):
        """BAU <nome|*> <x> <y> <z> [ticks [aberturas]]"""
        p = line.split()
        try:
            alvo = p[1]
            x, y, z = int(p[2]), int(p[3]), int(p[4])
            ticks = int(p[5]) if len(p) > 5 else self.args.bau_ticks
            ab = int(p[6]) if len(p) > 6 else self.args.bau_aberturas
        except (IndexError, ValueError):
            if len(p) > 1 and p[1] in (self.nome, "*"):
                self.L("BAU FALHA: linha mal formada (use: BAU <nome|*> x y z [ticks [aberturas]]):", line)
            return
        if alvo in (self.nome, "*"):
            self.iniciar_bau(x, y, z, ticks, ab)

    def passo_bau(self):
        if self.bau is None and self.bau_pendente is not None:
            x, y, z, ticks, ab = self.bau_pendente
            if self.gamemode != 1:
                if time.time() > self.bau_espera_ate:
                    self.bau_pendente = None
                    self.baus_resultado.append((False, "bot nao esta em criativo (modo %s); use 'gamemode 1 %s' no console" % (self.gamemode, self.nome)))
                    self.L("BAU FALHA:", self.baus_resultado[-1][1])
                return
            if not dentro_do_alcance(self.pos, x, y, z):
                self.bau_pendente = None
                self.baus_resultado.append((False, "bot longe do bau (pos %.1f %.1f %.1f); use 'tp %s x y z' antes" % (self.pos + (self.nome,))))
                self.L("BAU FALHA:", self.baus_resultado[-1][1])
                return
            try:
                self.bau = CicloBau(x, y, z, ticks, ab)
            except ValueError as e:
                self.bau_pendente = None
                self.baus_resultado.append((False, str(e)))
                self.L("BAU FALHA:", e)
                return
            self.bau_pendente = None
        if self.bau is not None:
            antes = len(self.bau.log)
            self.bau.passo(self)
            for linha in self.bau.log[antes:]:
                self.L("BAU", linha)
            if self.bau.fase == "fim":
                self.baus_resultado.append((self.bau.ok, self.bau.motivo))
                self.L("BAU ok" if self.bau.ok else "BAU FALHA: " + self.bau.motivo)
                self.bau = None

    def plugin(self, channel, data):
        self.send(0x17, string(channel) + struct.pack(">h", len(data)) + data)

    def rota_passo(self, t):
        """Posicao-alvo (x, z) no instante t (segundos desde o inicio), ou None se parado."""
        a = self.args
        cx, cz = self.centro
        v = a.velocidade
        L = a.tamanho
        if a.rota in ("parado", "bau"):
            return None
        d = v * t
        if a.rota == "linha":
            # triangular: 0 -> L -> 0 ... no eixo X, a partir do centro; cada bot numa faixa Z propria
            ciclo = 2 * L
            m = d % ciclo
            x = m if m <= L else ciclo - m
            return cx + x, cz + self.indice * 16.0
        if a.rota in ("circuito", "anel"):
            per = 4 * L
            m = d % per
            lado = int(m // L)
            r = m - lado * L
            pts = [(0, 0), (L, 0), (L, L), (0, L)]
            (x0, z0) = pts[lado]
            (x1, z1) = pts[(lado + 1) % 4]
            x = x0 + (x1 - x0) * r / L
            z = z0 + (z1 - z0) * r / L
            if a.rota == "anel":
                ang = 0.002 * t
                x, z = x * math.cos(ang) - z * math.sin(ang), x * math.sin(ang) + z * math.cos(ang)
            return cx + x, cz + z + self.indice * 16.0
        return None

    def ticker(self):
        a = self.args
        last_cmd = os.path.getsize(a.cmds) if a.cmds and os.path.exists(a.cmds) else 0
        prox = time.time()
        ultimo_log = 0
        bau_auto_feito = False
        yaw = 0.0
        while not self.fim and not self.parar_evt.is_set():
            prox += 0.05
            esp = prox - time.time()
            if esp > 0:
                time.sleep(esp)
            if not self.joined or self.pos is None:
                if time.time() - self.t_conn > self.args.espera_entrada:
                    self.L("NAO ENTROU em %ds (login preso no servidor?); encerrando" % self.args.espera_entrada)
                    self.erro = "nao entrou"
                    break
                continue
            try:
                t = time.time() - self.t_ini
                if a.tempo and t >= a.tempo:
                    self.L("tempo esgotado")
                    break
                alvo = self.rota_passo(t)
                if alvo is None or self.teleportado_agora:
                    self.send(0x06, struct.pack(">ddddff?", self.pos[0], self.pos[1], self.pos[1] + 1.62,
                                                self.pos[2], yaw, 0.0, True))
                else:
                    x, y, z = self.pos
                    tx, tz = alvo
                    dx, dz = tx - x, tz - z
                    dist = math.hypot(dx, dz)
                    passo = a.velocidade / 20.0
                    if dist > 40:  # longe demais do alvo (ex.: apos /tp): so anda, nao salta
                        dx, dz, dist = dx / dist * passo, dz / dist * passo, passo
                    elif dist > passo:
                        dx, dz = dx / dist * passo, dz / dist * passo
                    x, z = x + dx, z + dz
                    if dist > 1e-6:
                        yaw = math.degrees(math.atan2(-dx, dz))
                    self.pos = (x, y, z)
                    self.send(0x06, struct.pack(">ddddff?", x, y, y + 1.62, z, yaw, 0.0, True))
                self.pacotes_pos_enviados += 1
                if a.rota == "bau" and not bau_auto_feito and t >= a.bau_atraso:
                    bau_auto_feito = True
                    alvos = parse_baus(a.bau)
                    if not alvos:
                        self.L("BAU FALHA: --rota bau sem --bau x,y,z")
                    else:
                        bx, by, bz = alvos[self.indice % len(alvos)]
                        self.iniciar_bau(bx, by, bz, a.bau_ticks, a.bau_aberturas)
                self.passo_bau()
                if time.time() - ultimo_log > 15:
                    ultimo_log = time.time()
                    self.L("pos", round(self.pos[0], 1), round(self.pos[1], 1), round(self.pos[2], 1),
                           "chunks_recebidos", self.chunks_recebidos)
                if a.cmds and os.path.exists(a.cmds) and os.path.getsize(a.cmds) > last_cmd:
                    with open(a.cmds) as f:
                        f.seek(last_cmd)
                        novo = f.read()
                        last_cmd = f.tell()
                    for line in novo.splitlines():
                        line = line.strip()
                        if line == "SAIR":
                            self.L("saindo a pedido")
                            self.fim = True
                            return
                        if line.split(" ", 1)[0] == "BAU":
                            self.comando_bau(line)      # nunca vira chat; so o bot nomeado (ou *) age
                        elif line:
                            self.L("chat>", line)
                            self.send(0x01, string(line))
            except Exception as e:  # noqa: BLE001
                self.erro = repr(e)
                self.L("ticker erro", e)
                break
        self.fim = True
        try:
            self.sock.close()
        except Exception:  # noqa: BLE001
            pass

    teleportado_agora = False

    def run(self):
        a = self.args
        try:
            self.sock = conectar(a.porta)
            self.sock.settimeout(120)
            self.send(0x00, varint(5) + string("127.0.0.1\0FML\0") + struct.pack(">H", a.porta) + varint(2))
            self.send(0x00, string(self.nome))
            state = "login"
            acks = 0
            threading.Thread(target=self.ticker, daemon=True).start()
            while not self.fim and not self.parar_evt.is_set():
                pid, b = self.recv_packet()
                if state == "login":
                    if pid == 0x00:
                        self.L("LOGIN DISCONNECT:", b.string()[:300])
                        break
                    if pid == 0x02:
                        self.L("login ok")
                        state = "play"
                    continue
                if pid == 0x00:
                    (kid,) = b.unpack(">i")
                    self.send(0x00, struct.pack(">i", kid))
                elif pid == 0x01:
                    self.L("join game")
                    self.L("protocolo: Y short=%s, item int=%s, S23 chunkapi=%s" % (self.y_curto, self.item_int, self.s23_chunkapi))
                    try:
                        self.gamemode = ler_entrou(b.rest())
                        self.L("modo de jogo", self.gamemode)
                    except Exception:  # noqa: BLE001
                        pass
                    self.send(0x15, string("pt_BR") + bytes([a.visao, 0, 1, 1]) + b"\x01")
                elif pid == 0x08:
                    x, y, z, yaw, pitch = b.unpack(">dddff")
                    feet = y - 1.62
                    self.pos = (x, feet, z)
                    self.send(0x06, struct.pack(">ddddff?", x, feet, y, z, yaw, pitch, True))
                    if not self.joined:
                        self.t_ini = time.time()
                        if self.centro is None:
                            self.centro = (x, z)
                        self.L("pos inicial", round(x, 1), round(feet, 1), round(z, 1))
                    else:
                        self.L("teleportado para", round(x, 1), round(feet, 1), round(z, 1))
                        # a rota recomeca do ponto novo: o centro passa a ser onde o servidor nos pos
                        if a.rota != "parado" and a.seguir_tp:
                            self.centro = (x, z)
                            self.t_ini = time.time()
                    self.joined = True
                elif pid == ID_S2B_ESTADO:
                    motivo, valor = ler_estado_do_jogo(b.rest())
                    if motivo == 3:
                        self.gamemode = int(valor)
                        self.L("modo de jogo", self.gamemode)
                elif pid == ID_S2D_ABRIR:
                    self.janela_aberta = ler_abrir_janela(b.rest())
                elif pid == ID_S2E_FECHAR:
                    self.janela_aberta = None
                elif pid == ID_S23_BLOCO:
                    try:
                        x, y, z, bid, meta = ler_bloco_mudou(b.rest(), self.s23_chunkapi)
                        self.mudancas[(x, y, z)] = (bid, meta)
                    except (ValueError, struct.error, IndexError) as e:
                        if not self.s23_avisou:
                            self.s23_avisou = True
                            self.L("S23 ilegivel (so aviso uma vez):", e)
                elif pid == 0x21:
                    self.chunks_recebidos += 1
                elif pid == 0x26:
                    (n,) = b.unpack(">h")
                    self.chunks_recebidos += n
                elif pid == 0x3F:
                    ch = b.string()
                    (n,) = b.unpack(">h")
                    data = b.rest()[:n]
                    if ch == "FML|HS":
                        disc = struct.unpack_from(">b", data, 0)[0]
                        if disc == 0:
                            self.plugin("REGISTER", b"FML|HS\0FML\0FML|MP\0FORGE")
                            self.plugin("FML|HS", bytes([1, 2]))
                            ml = bytes([2]) + varint(len(self.mods)) + b"".join(
                                string(m) + string(v) for m, v in self.mods)
                            self.plugin("FML|HS", ml)
                        elif disc == 2:
                            self.plugin("FML|HS", bytes([0xFF, 2]))
                        elif disc == -1:
                            acks += 1
                            self.plugin("FML|HS", bytes([0xFF, 2 + acks]))
                elif pid == 0x40:
                    self.L("DISCONNECT:", b.string()[:300])
                    break
        except Exception as e:  # noqa: BLE001
            if not self.fim:
                self.erro = repr(e)
                self.L("fim:", repr(e))
        self.fim = True
        self.L("encerrado; chunks_recebidos", self.chunks_recebidos)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--porta", type=int, default=25565)
    ap.add_argument("--prefixo", default="Andarilho")
    ap.add_argument("--n", type=int, default=1)
    ap.add_argument("--nomes", help="nomes separados por virgula (substitui --prefixo/--n)")
    ap.add_argument("--rota", choices=["parado", "linha", "circuito", "anel", "bau"], default="linha")
    ap.add_argument("--tamanho", type=float, default=400.0, help="comprimento da linha ou lado do circuito, em blocos")
    ap.add_argument("--velocidade", type=float, default=8.0, help="blocos por segundo (maximo aceito pelo servidor: ~190)")
    ap.add_argument("--centros", help="x,z;x,z;... um por bot (centro da rota)")
    ap.add_argument("--tempo", type=float, default=60.0, help="segundos; 0 = ate SAIR")
    ap.add_argument("--visao", type=int, default=8, help="raio de visao pedido ao servidor (chunks)")
    ap.add_argument("--modlist", help="arquivo 'modid versao' (reserva se o ping falhar)")
    ap.add_argument("--cmds", help="arquivo de comandos; linha SAIR encerra")
    ap.add_argument("--seguir-tp", action="store_true", help="apos /tp, a rota recomeca do ponto novo")
    ap.add_argument("--espaco", type=float, default=1.0, help="segundos entre a entrada de um bot e a do proximo")
    ap.add_argument("--espera-entrada", type=int, default=90, help="segundos ate desistir se o bot nao entrar no jogo")
    ap.add_argument("--bau", help="modo bau: x,y,z;x,y,z... um bau por bot, na ordem (com --rota bau)")
    ap.add_argument("--protocolo", choices=["auto", "puro", "modificado"], default="auto",
                    help="formato dos pacotes do modo bau: puro (1.7.10), modificado (Y short, item int, S23 do ChunkAPI: servidor do Hoshiestar) ou auto (liga cada variante se o ping lista akashicbellow, endlessids, chunkapi)")
    ap.add_argument("--bau-ticks", type=int, default=40, help="ticks (20/s) com a janela do bau aberta antes de fechar")
    ap.add_argument("--bau-aberturas", type=int, default=1, help="quantas vezes abre e fecha antes de quebrar o bau")
    ap.add_argument("--bau-atraso", type=float, default=5.0, help="segundos depois de entrar ate comecar (com --rota bau)")
    ap.add_argument("--bau-espera-criativo", type=float, default=30.0, help="segundos esperando o bot virar criativo antes de desistir")
    ap.add_argument("--log", default="bots.log")
    args = ap.parse_args()

    nomes = args.nomes.split(",") if args.nomes else ["%s%d" % (args.prefixo, i + 1) for i in range(args.n)]
    centros = []
    if args.centros:
        for c in args.centros.split(";"):
            x, z = c.split(",")
            centros.append((float(x), float(z)))
    try:
        mods = descobrir_modlist(args.porta)
    except Exception as e:  # noqa: BLE001
        print("ping falhou (%r); usando --modlist" % (e,), file=sys.stderr)
        mods = []
    if not mods:
        mods = ler_modlist_arquivo(args.modlist)
    logf = open(args.log, "a", buffering=1)
    parar = threading.Event()
    bots = []
    for i, nome in enumerate(nomes):
        centro = centros[i] if i < len(centros) else None
        b = Bot(nome, args, mods, centro, i, logf, parar)
        bots.append(b)
        b.start()
        time.sleep(args.espaco)
    print("bots:", ",".join(nomes), "mods:", len(mods), flush=True)
    try:
        while any(b.is_alive() for b in bots):
            time.sleep(0.5)
    except KeyboardInterrupt:
        parar.set()
    log("main", logf, "todos encerrados; erros:", [b.erro for b in bots if b.erro])


if __name__ == "__main__":
    main()
