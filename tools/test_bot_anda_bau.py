#!/usr/bin/env python3
"""Teste isolado do modo BAU do bot_anda.py (sem Minecraft, sem servidor real: so 127.0.0.1 e um servidor FALSO de
poucas linhas que fala o pedaco do protocolo 1.7.10 que o bot usa).

  python3 -I tools/test_bot_anda_bau.py          (saida 0 = passou)

1. Bytes dos pacotes (C08, C07, C0D) contra o layout lido no codigo do jogo (readPacketData/writePacketData de
   C08PacketPlayerBlockPlacement, C07PacketPlayerDigging, C0DPacketCloseWindow; eclipse/Clean do fork) e contra o
   bytecode do AkashicBellow (MixinC08..._SignedY e MixinC07..._SignedY: Y vira short COM SINAL; o servidor real do
   Hoshiestar o carrega e derrubou a conexao do bot quando o Y foi ubyte): escritos aqui a mao, byte a byte, nao pelas
   funcoes do bot.
2. Leitores dos pacotes do servidor (S2D, S23, S01, S2B) contra bytes montados a mao pelo layout de writePacketData.
3. Ciclo inteiro contra o servidor falso: login, entrada, criativo por S2B, clique -> S2D, N ticks, C0D, C07 status 0 e 2,
   S23 de ar. Confere a ORDEM dos pacotes recebidos e o intervalo entre abrir e fechar.
4. Falhas que o bot tem de DIZER (nao pode dar como feito): servidor que nao abre a janela; servidor que nao quebra o
   bloco; bot nao criativo; bot longe do bau; y fora de 0..255.
5. protocolo puro e protocolo do Hoshiestar (Y short, id de item int, S23 do ChunkAPI), com escolha automatica pela lista
   de mods do servidor; bau em y < 0 (S23 com y de 12 bits com sinal).
6. A linha BAU de outro bot nao vira chat nem faz nada (so o bot nomeado, ou *).
Nao verificado aqui: o comportamento do servidor REAL (Crucible) diante dos pacotes; isso e o teste de servidor.
"""
import argparse
import io
import os
import socket
import struct
import sys
import threading
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bot_anda as B  # noqa: E402


def varint(n):
    return B.varint(n)


def pacote(pid, dados=b""):
    corpo = varint(pid) + dados
    return varint(len(corpo)) + corpo


class ServidorFalso(threading.Thread):
    """Aceita um bot, faz o login, manda S01 + S08 e depois reage: C08 -> S2D (ou nada), C07 status 0 -> S23 ar (ou nada)."""

    def __init__(self, abrir=True, quebrar=True, gamemode_ao_entrar=0, mandar_criativo=True, janela=7, modificado=False, olho_y=7.62):
        super().__init__(daemon=True)
        self.sock = socket.socket()
        self.sock.bind(("127.0.0.1", 0))
        self.sock.listen(1)
        self.porta = self.sock.getsockname()[1]
        self.abrir, self.quebrar = abrir, quebrar
        self.gm0, self.mandar_criativo, self.janela = gamemode_ao_entrar, mandar_criativo, janela
        self.modificado, self.olho_y = modificado, olho_y
        self.recebidos = []     # (hora, id, bytes do corpo)
        self.fim = threading.Event()

    def ler(self, c):
        n = sh = 0
        while True:
            b = c.recv(1)
            if not b:
                raise EOFError
            n |= (b[0] & 0x7F) << sh
            sh += 7
            if not b[0] & 0x80:
                break
        dados = b""
        while len(dados) < n:
            m = c.recv(n - len(dados))
            if not m:
                raise EOFError
            dados += m
        i = 0
        pid = 0
        sh = 0
        while True:
            pid |= (dados[i] & 0x7F) << sh
            sh += 7
            i += 1
            if not dados[i - 1] & 0x80:
                break
        return pid, dados[i:]

    def run(self):
        c = None
        try:
            c, _ = self.sock.accept()
            c.settimeout(20)
            self.ler(c)                 # handshake
            self.ler(c)                 # login start
            nome = "Falso"
            c.sendall(pacote(0x02, B.string("00000000-0000-0000-0000-000000000000") + B.string(nome)))
            # S01 entrou: int eid, ubyte modo, byte dim, ubyte dificuldade, ubyte max jogadores, string tipo
            c.sendall(pacote(0x01, struct.pack(">iBbBB", 1, self.gm0, 0, 0, 20) + B.string("flat")))
            # S08 posicao: double x, double y (olho), double z, float yaw, float pitch, bool no chao
            c.sendall(pacote(0x08, struct.pack(">dddff?", 10.5, self.olho_y, 20.5, 0.0, 0.0, False)))
            if self.mandar_criativo:
                c.sendall(pacote(0x2B, struct.pack(">Bf", 3, 1.0)))
            while not self.fim.is_set():
                pid, corpo = self.ler(c)
                if pid in (0x06, 0x15):     # posicao e configuracoes do cliente: ruido de fundo
                    continue
                self.recebidos.append((time.time(), pid, corpo))
                if pid == 0x08 and self.abrir:
                    # S2D: ubyte id, ubyte tipo (0 = bau), string titulo, ubyte slots, bool usa titulo
                    c.sendall(pacote(0x2D, struct.pack(">BB", self.janela, 0) + B.string("container.chest") + struct.pack(">B?", 27, True)))
                if pid == 0x07 and corpo[0] == 0 and self.quebrar:
                    x, y, z = struct.unpack_from(">ihi" if self.modificado else ">iBi", corpo, 1)
                    c.sendall(pacote(0x23, self.s23_ar(x, y, z)))
        except (EOFError, OSError, socket.timeout):
            pass
        finally:
            if c is not None:
                try:
                    c.close()
                except Exception:  # noqa: BLE001
                    pass

    def s23_ar(self, x, y, z):
        """S23 'bloco virou ar' no formato do servidor: puro, ou o do ChunkAPI + EndlessIDs (montado a mao pelo bytecode)."""
        if not self.modificado:
            return struct.pack(">iBi", x, y & 0xFF, z) + varint(0) + struct.pack(">B", 0)
        pos = ((x & 0x3FFFFFF) << 38) | ((y & 0xFFF) << 26) | (z & 0x3FFFFFF)
        corpo = struct.pack(">Q", pos) + struct.pack(">i", 2)
        corpo += B.string("endlessids:blockid") + struct.pack(">i", 0)
        corpo += B.string("endlessids:metadata") + struct.pack(">H", 0)
        return corpo

    def parar(self):
        self.fim.set()
        try:
            self.sock.close()
        except OSError:
            pass


def args(**kw):
    a = argparse.Namespace(porta=0, rota="parado", tamanho=400.0, velocidade=8.0, tempo=0.0, visao=4, cmds=None,
                           seguir_tp=False, espera_entrada=30, bau=None, bau_ticks=10, bau_aberturas=1, bau_atraso=0.0,
                           bau_espera_criativo=2.0, protocolo="puro")
    for k, v in kw.items():
        setattr(a, k, v)
    return a


def rodar_bot(srv, a, esperar_resultados=1, limite=20, depois_de_entrar=None):
    """Sobe o Bot real contra o servidor falso; devolve (bot, texto do log). `depois_de_entrar(bot)` roda quando ele entra."""
    srv.start()
    a.porta = srv.porta
    log = io.StringIO()
    log.flush = lambda: None
    parar = threading.Event()
    bot = B.Bot("Falso", a, [], None, 0, log, parar)
    bot.start()
    t0 = time.time()
    chamado = False
    while time.time() - t0 < limite:
        if depois_de_entrar and not chamado and bot.joined and bot.pos is not None:
            chamado = True
            depois_de_entrar(bot)
        if len(bot.baus_resultado) >= esperar_resultados:
            break
        time.sleep(0.05)
    time.sleep(0.2)
    parar.set()
    bot.fim = True
    srv.parar()
    return bot, log.getvalue()


class TestePacotes(unittest.TestCase):
    def test_c08_bytes(self):
        # int 100, ubyte 64, int -200, ubyte face 1, slot short -1, cursor 8 8 8
        esperado = bytes([0, 0, 0, 100, 64, 0xFF, 0xFF, 0xFF, 0x38, 1, 0xFF, 0xFF, 8, 8, 8])
        self.assertEqual(B.pacote_colocar_bloco(100, 64, -200), esperado)
        self.assertEqual(len(B.pacote_colocar_bloco(0, 0, 0)), 15)

    def test_c07_bytes(self):
        esperado = bytes([2, 0, 0, 0, 100, 64, 0xFF, 0xFF, 0xFF, 0x38, 1])
        self.assertEqual(B.pacote_escavar(2, 100, 64, -200), esperado)
        self.assertEqual(B.pacote_escavar(0, 1, 2, 3)[0], 0)

    def test_c0d_bytes(self):
        self.assertEqual(B.pacote_fechar_janela(7), bytes([7]))
        self.assertEqual(B.pacote_fechar_janela(200), bytes([200]))

    def test_y_fora_do_ubyte(self):
        with self.assertRaises(ValueError):
            B.pacote_colocar_bloco(0, -5, 0)
        with self.assertRaises(ValueError):
            B.pacote_escavar(0, 0, 256, 0)

    def test_protocolo_modificado_do_hoshiestar(self):
        # C08: int x, SHORT y (AkashicBellow), int z, ubyte face, slot com id INT -1 (EndlessIDs), ubyte x3 = 18 bytes
        esperado = bytes([0, 0, 0, 100, 0xFF, 0xE2, 0xFF, 0xFF, 0xFF, 0x38, 1, 0xFF, 0xFF, 0xFF, 0xFF, 8, 8, 8])     # y = -30
        self.assertEqual(B.pacote_colocar_bloco(100, -30, -200, y_curto=True, item_int=True), esperado)
        self.assertEqual(len(B.pacote_colocar_bloco(0, 64, 0, y_curto=True, item_int=True)), 18)
        self.assertEqual(len(B.pacote_colocar_bloco(0, 64, 0, y_curto=True, item_int=False)), 16)
        # C07: ubyte status, int x, SHORT y, int z, ubyte face (12 bytes)
        esp7 = bytes([2, 0, 0, 0, 100, 0xFF, 0xE2, 0xFF, 0xFF, 0xFF, 0x38, 1])
        self.assertEqual(B.pacote_escavar(2, 100, -30, -200, y_curto=True), esp7)
        with self.assertRaises(ValueError):
            B.pacote_escavar(0, 0, 40000, 0, y_curto=True)

    def test_s23_do_chunkapi(self):
        # long: x=-5 (26 bits), y=-30 (12 bits), z=77 (26 bits); N=2; endlessids:blockid int 54; endlessids:metadata ushort 3
        pos = ((-5 & 0x3FFFFFF) << 38) | ((-30 & 0xFFF) << 26) | (77 & 0x3FFFFFF)
        dados = struct.pack(">Q", pos) + struct.pack(">i", 2) + B.string("endlessids:blockid") + struct.pack(">i", 54) \
            + B.string("endlessids:metadata") + struct.pack(">H", 3)
        self.assertEqual(B.ler_bloco_mudou(dados, chunkapi=True), (-5, -30, 77, 54, 3))
        vanilla = struct.pack(">Q", pos) + struct.pack(">i", 2) + B.string("minecraft:blockid") + struct.pack(">H", 7) \
            + B.string("minecraft:metadata") + struct.pack(">B", 1)
        self.assertEqual(B.ler_bloco_mudou(vanilla, chunkapi=True), (-5, -30, 77, 7, 1))
        with self.assertRaises(ValueError):
            B.ler_bloco_mudou(struct.pack(">Q", pos) + struct.pack(">i", 1) + B.string("outro:coisa"), chunkapi=True)

    def test_ids_dos_pacotes(self):
        self.assertEqual((B.ID_C07_ESCAVAR, B.ID_C08_COLOCAR, B.ID_C0D_FECHAR), (7, 8, 13))
        self.assertEqual((B.ID_S2D_ABRIR, B.ID_S23_BLOCO, B.ID_S2B_ESTADO, B.ID_S2E_FECHAR), (45, 35, 43, 46))

    def test_leitores(self):
        s2d = bytes([9, 0]) + B.string("container.chest") + bytes([27, 1])
        j = B.ler_abrir_janela(s2d)
        self.assertEqual((j["id"], j["tipo"], j["titulo"], j["slots"]), (9, 0, "container.chest", 27))
        s23 = struct.pack(">iBi", -5, 64, 77) + bytes([0x00]) + bytes([0])
        self.assertEqual(B.ler_bloco_mudou(s23), (-5, 64, 77, 0, 0))
        s23b = struct.pack(">iBi", 1, 2, 3) + varint(54) + bytes([4])
        self.assertEqual(B.ler_bloco_mudou(s23b), (1, 2, 3, 54, 4))
        self.assertEqual(B.ler_entrou(struct.pack(">iB", 1, 0x09) + b"xxxx"), 1)     # bit 8 = hardcore
        self.assertEqual(B.ler_estado_do_jogo(struct.pack(">Bf", 3, 1.0)), (3, 1.0))

    def test_alcance(self):
        self.assertTrue(B.dentro_do_alcance((0.0, 4.0, 0.0), 3, 5, 0))
        self.assertFalse(B.dentro_do_alcance((0.0, 4.0, 0.0), 30, 5, 0))


class TesteCiclo(unittest.TestCase):
    def test_ciclo_completo(self):
        srv = ServidorFalso()
        bot, log = rodar_bot(srv, args(rota="bau", bau="12,7,20", bau_ticks=12))
        self.assertEqual(bot.baus_resultado, [(True, "")], log)
        ids = [(p, c) for _, p, c in srv.recebidos]
        # ordem: C08 (abrir), C0D (fechar a janela 7), C07 status 0, C07 status 2
        self.assertEqual([p for p, _ in ids], [0x08, 0x0D, 0x07, 0x07], log)
        self.assertEqual(ids[0][1], bytes([0, 0, 0, 12, 7, 0, 0, 0, 20, 1, 0xFF, 0xFF, 8, 8, 8]))
        self.assertEqual(ids[1][1], bytes([7]))
        self.assertEqual(ids[2][1], bytes([0, 0, 0, 0, 12, 7, 0, 0, 0, 20, 1]))
        self.assertEqual(ids[3][1], bytes([2, 0, 0, 0, 12, 7, 0, 0, 0, 20, 1]))
        # 12 ticks de 50 ms entre a janela abrir e o C0D sair (folga de agendamento)
        dt = srv.recebidos[1][0] - srv.recebidos[0][0]
        self.assertGreaterEqual(dt, 12 * 0.05 - 0.06, "abriu e fechou rapido demais: %.3f s" % dt)
        self.assertLess(dt, 12 * 0.05 + 1.0, "demorou demais: %.3f s" % dt)
        self.assertIn("BAU ok", log)
        self.assertIn("janela 7 aberta", log)
        self.assertIn("S23: bloco virou ar", log)

    def test_duas_aberturas(self):
        srv = ServidorFalso()
        bot, log = rodar_bot(srv, args(rota="bau", bau="12,7,20", bau_ticks=4, bau_aberturas=2))
        self.assertEqual(bot.baus_resultado, [(True, "")], log)
        self.assertEqual([p for _, p, _ in srv.recebidos], [0x08, 0x0D, 0x08, 0x0D, 0x07, 0x07], log)

    def test_comando_por_linha(self):
        srv = ServidorFalso()
        bot, log = rodar_bot(srv, args(), depois_de_entrar=lambda b: b.comando_bau("BAU Falso 12 7 20 6"))
        self.assertEqual(bot.baus_resultado, [(True, "")], log)
        self.assertNotIn("chat>", log)

    def test_linha_bau_de_outro_bot_nao_faz_nada_nem_vira_chat(self):
        srv = ServidorFalso()
        bot, log = rodar_bot(srv, args(), esperar_resultados=1, limite=2,
                             depois_de_entrar=lambda b: b.comando_bau("BAU OutroBot 12 7 20 6"))
        self.assertEqual(bot.baus_resultado, [], log)
        self.assertEqual(srv.recebidos, [])

    def test_falha_servidor_nao_abre(self):
        srv = ServidorFalso(abrir=False)
        bot, log = rodar_bot(srv, args(rota="bau", bau="12,7,20", bau_ticks=4), limite=15)
        self.assertEqual(len(bot.baus_resultado), 1, log)
        self.assertFalse(bot.baus_resultado[0][0])
        self.assertIn("nao abriu janela", bot.baus_resultado[0][1])
        self.assertEqual([p for _, p, _ in srv.recebidos], [0x08], "nao pode fechar nem quebrar sem janela")

    def test_falha_servidor_nao_quebra(self):
        srv = ServidorFalso(quebrar=False)
        bot, log = rodar_bot(srv, args(rota="bau", bau="12,7,20", bau_ticks=4), limite=15)
        self.assertEqual(len(bot.baus_resultado), 1, log)
        self.assertFalse(bot.baus_resultado[0][0])
        self.assertIn("nao mandou 'bloco virou ar'", bot.baus_resultado[0][1])

    def test_nao_criativo(self):
        srv = ServidorFalso(mandar_criativo=False)
        bot, log = rodar_bot(srv, args(rota="bau", bau="12,7,20", bau_espera_criativo=1.0), limite=10)
        self.assertEqual(len(bot.baus_resultado), 1, log)
        self.assertFalse(bot.baus_resultado[0][0])
        self.assertIn("nao esta em criativo", bot.baus_resultado[0][1])
        self.assertEqual(srv.recebidos, [], "nao pode mandar clique se nao esta em criativo")

    def test_longe_do_bau(self):
        srv = ServidorFalso()
        bot, log = rodar_bot(srv, args(rota="bau", bau="500,7,500"), limite=10)
        self.assertFalse(bot.baus_resultado[0][0], log)
        self.assertIn("longe do bau", bot.baus_resultado[0][1])
        self.assertEqual(srv.recebidos, [])

    def test_y_negativo_sem_y_curto_falha_sem_enviar(self):
        srv = ServidorFalso()
        bot, log = rodar_bot(srv, args(rota="bau", bau="12,-30,20"), limite=10)
        self.assertFalse(bot.baus_resultado[0][0], log)
        self.assertEqual(srv.recebidos, [])

    def test_ciclo_no_formato_do_hoshiestar(self):
        srv = ServidorFalso(modificado=True)
        bot, log = rodar_bot(srv, args(rota="bau", bau="12,7,20", bau_ticks=6, protocolo="modificado"))
        self.assertEqual(bot.baus_resultado, [(True, "")], log)
        self.assertEqual(srv.recebidos[0][2], bytes([0, 0, 0, 12, 0, 7, 0, 0, 0, 20, 1, 0xFF, 0xFF, 0xFF, 0xFF, 8, 8, 8]))
        self.assertEqual(srv.recebidos[2][2], bytes([0, 0, 0, 0, 12, 0, 7, 0, 0, 0, 20, 1]))

    def test_bau_fundo_y_negativo_confirmado_pelo_s23_do_chunkapi(self):
        srv = ServidorFalso(modificado=True, olho_y=0.62)       # bot no y = -1, perto do bau em y = -3
        bot, log = rodar_bot(srv, args(rota="bau", bau="12,-3,20", bau_ticks=4, protocolo="modificado"), limite=15)
        self.assertEqual(bot.baus_resultado, [(True, "")], log)
        self.assertEqual(srv.recebidos[0][2][4:6], bytes([0xFF, 0xFD]))       # y = -3 como short com sinal

    def test_auto_escolhe_cada_variante_pela_lista_de_mods(self):
        def bot(pr, mods):
            return B.Bot("X", args(protocolo=pr), mods, None, 0, io.StringIO(), threading.Event())
        for pr, mods, esperado in (("auto", [("akashicbellow", "1"), ("endlessids", "1"), ("chunkapi", "1")], (True, True, True)),
                                   ("auto", [("akashicbellow", "1")], (True, False, False)),
                                   ("auto", [], (False, False, False)),
                                   ("modificado", [], (True, True, True)),
                                   ("puro", [("akashicbellow", "1"), ("endlessids", "1")], (False, False, False))):
            b = bot(pr, mods)
            self.assertEqual((b.y_curto, b.item_int, b.s23_chunkapi), esperado, (pr, mods))


if __name__ == "__main__":
    unittest.main(verbosity=2)
