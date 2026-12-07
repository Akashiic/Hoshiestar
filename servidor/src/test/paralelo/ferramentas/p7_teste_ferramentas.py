#!/usr/bin/env python3
"""Teste isolado (sem servidor, sem mundo) das pecas puras das ferramentas do passo 7 / 7b.

  python3 -I src/test/paralelo/ferramentas/p7_teste_ferramentas.py        (saida 0 = passou)

Cobre: a hora das linhas do console com e sem o prefixo [HH:MM:SS] (m3 da revisao do passo 7), a distancia de visao fixada
no spigot.yml e no server.properties (e a conferencia sem imprimir valor), a posicao unica do bot, a leitura do 'motivos' e do
'estado' (inclusive os 'invalidos ignorados'), a leitura das respostas de setblock e o parse do `hoshie regioes`.
Os provas com mundo salvo e console reais ficam nos relatorios (p7_janela.py / p7_lotes.py sobre p7/ e p7b/).
"""
import os
import sys
import tempfile
import unittest
from unittest import mock
import warnings

warnings.simplefilter("ignore")      # arquivos abertos sem 'with' nas ferramentas: so ruido aqui
# pastas temporarias dentro do scratchpad da sessao (HOSHIE_SCRATCH), nao em /tmp
tempfile.tempdir = os.path.join(os.environ.get("HOSHIE_SCRATCH", "/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad"), "tmp")
os.makedirs(tempfile.tempdir, exist_ok=True)
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
os.environ.setdefault("P7_SAIDA", tempfile.mkdtemp(prefix="p7teste-"))
import p7lib as L  # noqa: E402
import p7_sites as sites  # noqa: E402
import p7_lotes as LOTES  # noqa: E402
import p7_prep as PREP  # noqa: E402
import p7b_fotos as PF  # noqa: E402
import p8_24h as P8  # noqa: E402
r = L.r

CONSOLE = """[16:14:50] [Server thread/INFO] [STDOUT]: algo com CONSERVACAO SUSPEITA no meio
[Hoshiestar] [paralelo] [direto] [Thread-8] [paralelo] parada: CONSERVACAO SUSPEITA so neste caso
  (a regra de parada ja tinha sido chamada ha 10 s, por outra chamada)
[16:14:51] [Server thread/INFO] [net.minecraft.server.MinecraftServer]: Block placed
"""


class TesteHoras(unittest.TestCase):
    def test_com_e_sem_prefixo(self):
        self.assertEqual(r.horas_das_linhas(CONSOLE, "CONSERVACAO SUSPEITA"), ["16:14:50", "-"])
        self.assertEqual(r.horas_das_linhas(CONSOLE, "ja tinha sido chamada"), ["-"])
        self.assertEqual(r.horas_das_linhas(CONSOLE, "Block placed"), ["16:14:51"])
        self.assertEqual(r.horas_das_linhas(CONSOLE, "nao existe"), [])


class TesteVisao(unittest.TestCase):
    def copia(self, props="view-distance=10\nlevel-name=x\n", spigot="world-settings:\n  default:\n    view-distance: 7\n    x: 1\n"):
        d = tempfile.mkdtemp(prefix="p7copia-")
        open(d + "/server.properties", "w").write(props)
        if spigot is not None:
            open(d + "/spigot.yml", "w").write(spigot)
        return d

    def test_fixa_nos_dois_e_confere(self):
        d = self.copia()
        self.assertFalse(L.conferir_visao_arquivo(d, 4))
        L.fixar_visao(d, 4)
        self.assertTrue(L.conferir_visao_arquivo(d, 4))
        self.assertIn("view-distance=4", open(d + "/server.properties").read())
        self.assertIn("    view-distance: 4", open(d + "/spigot.yml").read())
        self.assertIn("    x: 1", open(d + "/spigot.yml").read())      # o resto do arquivo nao muda

    def test_diferenca_so_no_spigot_e_pega(self):
        d = self.copia(props="view-distance=4\n")
        self.assertFalse(L.conferir_visao_arquivo(d, 4))         # spigot.yml tem 7

    def test_sem_spigot_yml_ainda(self):
        d = self.copia(spigot=None)
        L.fixar_visao(d, 4)
        self.assertTrue(L.conferir_visao_arquivo(d, 4))

    def test_duas_chaves_no_spigot_recusa(self):
        d = self.copia(spigot="world-settings:\n  default:\n    view-distance: 7\n  mundo:\n    view-distance: 9\n")
        with self.assertRaises(SystemExit):
            L.fixar_visao(d, 4)


class TesteSitios(unittest.TestCase):
    def test_bot_pos_unico(self):
        self.assertEqual(sites.bot_posicoes(), [sites.bot_pos(s) for s in sites.SITIOS])
        for s in sites.SITIOS:
            self.assertEqual(sites.bot_pos(s), (s[0], s[1], s[2] + sites.BOT_DZ))
        # p7_boot.bot_pos devolve exatamente isto (conferido por texto: o modulo sobe um boot ao ser importado)
        fonte = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "p7_boot.py")).read()
        self.assertIn("return sites.bot_posicoes()", fonte)

    def test_janela_em_volta_do_bot(self):
        s = sites.SITIOS[0]
        j = sites.janela_bot(s, 4)
        self.assertEqual(len(j), 81)
        self.assertIn((s[1] >> 4, (s[2] + sites.BOT_DZ) >> 4), j)

    def test_varredura_cobre_a_janela_com_margem(self):
        dono = PREP.chunks_varridos([sites.SITIOS[0]])
        self.assertTrue(sites.janela_bot(sites.SITIOS[0], L.VIEW + 1) <= set(dono))      # janela do teste + margem do G1
        self.assertEqual(len(dono), (2 * (L.VIEW + PREP.MARGEM) + 1) ** 2)


class TesteLeituras(unittest.TestCase):
    def test_motivos(self):
        txt = ("      10200x  G3: tile de classe nao liberada: net.minecraft.tileentity.TileEntityMobSpawner  (ex.: 1283, -57, 89)\n"
               "      20x  G1: chunk de outra regiao (ou sem regiao) nos 3x3 em volta de um tile  (ex.: 4093, 4, 3197)\n"
               "      100x  portao da dimensao: aquecimento  (ex.: 1283, -57, 89)\n")
        m = PREP.ler_motivos(txt)
        self.assertEqual(m["G3: tile de classe nao liberada: net.minecraft.tileentity.TileEntityMobSpawner"], (10200, (1283, -57, 89)))
        self.assertEqual(m["G1: chunk de outra regiao (ou sem regiao) nos 3x3 em volta de um tile"], (20, (4093, 4, 3197)))
        self.assertEqual(m["portao da dimensao: aquecimento"][0], 100)

    def test_estado_com_invalidos(self):
        d = {}
        tmp = tempfile.mkdtemp()
        cl = os.path.join(tmp, "console.log")
        open(cl, "w").write("x ultimo tick: regioes elegiveis 4 de 8 com tile; tiles no contexto da fase 132 de 243 validos (sem regiao: 0; "
                            "invalidos ignorados: 19; barrados pelo firewall: 0); lotes sujos 0\n"
                            "      #7 dim 0 x 3072..4351 z 3072..3327 | 162 chunks 37 tiles 35 ents | rodada 0.2 ms (p95 0.3) | N 1 | TPS 20.0 | normal\n")
        est, reg, mot = LOTES.ler_console(cl)
        self.assertEqual(est, [(4, 8, 132, 243, 19)])
        self.assertEqual(reg[0][0]["chunks"], 162)
        self.assertEqual((reg[0][0]["x0"], reg[0][0]["z1"], reg[0][0]["tiles"]), (3072, 3327, 37))
        self.assertEqual(LOTES.raio_dos_chunks([dict(reg[0][0], chunks=81, x0=0, x1=255, z0=3072, z1=3327)], __import__("p7_janela").bots_padrao()), 4)

    def test_motivos_que_crescem_na_caixa(self):
        caixas = [dict(x0=3072, x1=4351, z0=3072, z1=3327), dict(x0=0, x1=255, z0=-1536, z1=-1281)]
        m1 = {"G3: a": (10, (3130, 19, 3309)), "G3: b": (5, (84, 5, -1402)), "G1: c": (7, (4173, 4, -3203))}
        m2 = {"G3: a": (10, (3130, 19, 3309)), "G3: b": (9, (84, 5, -1402)), "G1: c": (20, (4173, 4, -3203))}
        self.assertEqual(PREP.crescem_na_caixa(m1, m2, caixas, "E"), 0)       # 'a' parou; 'b' e 'c' crescem fora da caixa de E
        self.assertEqual(PREP.crescem_na_caixa(m1, m2, caixas, "D"), 1)       # 'b' cresce com exemplo na caixa de D
        m2["G3: a"] = (11, (3130, 19, 3309))
        self.assertEqual(PREP.crescem_na_caixa(m1, m2, caixas, "E"), 1)

    def test_respostas_do_setblock(self):
        txt = ("[09:57:07] [Server thread/INFO] [net.minecraft.server.MinecraftServer]: Block placed\n"
               "[09:57:07] [Server thread/INFO] [net.minecraft.server.MinecraftServer]: Cannot place block outside of the world\n"
               "[09:57:07] [Server thread/INFO] [net.minecraft.server.MinecraftServer]: The block couldn't be placed\n")
        self.assertEqual([PREP.RESP[x] for x in PREP.RE_RESP.findall(txt)], ["ok", "fora", "igual"])

    def test_comandos_de_remocao_fenda_vira_pedra_antes(self):
        cmds = PREP.comandos_de_remocao([("SitioD", "TileEntityRift", (84, 5, -1402)), ("SitioD", "Chest", (1, 2, 3))])
        self.assertEqual(cmds, ["setblock 84 5 -1402 minecraft:stone 0 replace", "setblock 84 5 -1402 minecraft:air 0 replace",
                                "setblock 1 2 3 minecraft:air 0 replace"])


# Linhas REAIS do console do boot 'main' do 7b (mundo-main-console.log, linhas 24099 a 24105, so com a parte do meio das
# classes encurtada): todas tem "[STDOUT]" E "sendRawMessage", e e por isso que o filtro antigo dava arquivo vazio.
_P = "[21:58:50] [Server thread/INFO] [STDOUT]: [org.bukkit.craftbukkit.v1_7_R4.command.CraftConsoleCommandSender:sendRawMessage:26]: "
LIVRO_REAL = (_P + "matriz em 1430,103,163 (dim 0): 124 coordenadas de celula, 124 com celula, 0 sem; capacidade 1.24E11\n"
              + _P + "  soma direta das celulas: 4.95979928E10 J\n"
              + _P + "  leitura normal (getEnergy): 4.95979928E10 J; iguais bit a bit: sim\n"
              + _P + "  extra 1429,103,163 (TileEntityEnergyCube): 1999200.0 J\n"
              + _P + "  extra 1429,104,163 (TileEntityEnergyCube): 8000.0 J\n"
              + _P + "  livro-caixa (soma direta + extras): 4.96E10 J\n"
              + _P + "  Hoshiestar (modo desligado): correcao nao aplicada nesta classe (Mekanism original)\n"
              + _P + "contar regiao 1: pedido (roda no fim do proximo tick; saida hoshiestar/contar-main-t0-r1.txt)\n"
              + "[21:58:50] [Server thread/INFO] [Hoshiestar]: [Hoshiestar] orcamento (teste): contar regiao 1: 296 tiles\n"
              + "[21:58:51] [Server thread/INFO] [STDOUT]: [x.y.Z:foo:9]: linha de outro codigo com a palavra livro\n")


class TesteLivro(unittest.TestCase):
    def test_filtro_do_livro_nao_da_vazio_com_linhas_reais(self):
        ls = PF.linhas_do_livro(LIVRO_REAL)
        self.assertEqual(len(ls), 7)                       # matriz, soma, leitura, 2 extras, livro-caixa, linha do Hoshiestar
        self.assertTrue(ls[0].startswith("matriz em 1430,103,163"))
        self.assertTrue(any("livro-caixa" in l for l in ls))
        self.assertTrue(all("sendRawMessage" not in l and "STDOUT" not in l for l in ls))    # prefixo tirado
        self.assertFalse(any("contar regiao" in l or "outro codigo" in l for l in ls))        # e nada de fora da resposta

    def test_numero_do_livro_caixa(self):
        self.assertEqual(PF.livro_caixa(PF.limpa_tudo(LIVRO_REAL)), 4.96e10)
        self.assertEqual(PF.livro_caixa(LIVRO_REAL), 4.96e10)      # tambem funciona no texto cru
        self.assertIsNone(PF.livro_caixa("nada"))


class TesteReligarSemApagarJogador(unittest.TestCase):
    def _rodar(self, apagar):
        from unittest import mock
        raiz = tempfile.mkdtemp(prefix="p7restaura-")
        base = raiz + "/base"
        os.makedirs(base + "/playerdata")
        open(base + "/level.dat", "w").write("x")
        open(base + "/playerdata/abc.dat", "w").write("inventario")
        copia = raiz + "/copia"
        os.makedirs(copia)
        open(copia + "/server.properties", "w").write("view-distance=10\n")
        with mock.patch.object(L, "COPIA", copia), mock.patch.object(r, "algum_servidor", lambda: []):
            if apagar is None:
                L.preparar_copia(base, "x: 1\n", view=4)
            else:
                L.preparar_copia(base, "x: 1\n", view=4, apagar_playerdata=apagar)
        return os.listdir(copia + "/" + r.MUNDO + "/playerdata")

    def test_padrao_apaga_como_sempre(self):
        self.assertEqual(self._rodar(None), [])
        self.assertEqual(self._rodar(True), [])

    def test_religar_mantem_o_jogador(self):
        self.assertEqual(self._rodar(False), ["abc.dat"])


class TesteDriver24h(unittest.TestCase):
    def test_duracao(self):
        self.assertEqual(P8.duracao_s("24h"), 86400)
        self.assertEqual(P8.duracao_s("90m"), 5400)
        self.assertEqual(P8.duracao_s("600"), 600)
        self.assertEqual(P8.duracao_s("1h30m"), 5400)
        with self.assertRaises(ValueError):
            P8.duracao_s("abc")

    def test_excecoes_nossas_por_offset(self):
        t = ("[10:00:00] [Server thread/INFO] [Hoshiestar]: [Hoshiestar] tudo normal\n"
             "[10:00:01] [Server thread/ERROR] [Hoshiestar]: [Hoshiestar] [paralelo] emergencia (erro nosso): falha\n"
             "java.lang.IllegalStateException: x\n"
             "\tat hoshiestar.paralelo.Lote.ticar(Lote.java:179)\n"
             "\tat java.lang.Thread.run(Thread.java:750)\n"
             "[10:00:02] [Server thread/WARN]: Can't keep up! Did the system time change, or is the server overloaded?\n"
             "Exception in thread \"Thread-9\" java.lang.NullPointerException\n"
             "\tat net.minecraft.world.World.foo(World.java:1)\n")
        c, ex = P8.classificar_log(t)
        self.assertEqual(c["nossa"], 2)            # a linha de emergencia e a linha do stack com hoshiestar
        self.assertEqual(c["excecao"], 2)          # IllegalStateException e NullPointerException
        self.assertEqual(c["cant_keep_up"], 1)
        c2, _ = P8.classificar_log("[10:00:00] [Server thread/INFO] [Hoshiestar]: [Hoshiestar] [vigia] o tick #1 terminou depois de 4130 ms\n")
        self.assertEqual((c2["nossa"], c2["excecao"], c2["vigia"]), (0, 0, 1))

    def test_heap_do_heap_info(self):
        j = ("Picked up JAVA_TOOL_OPTIONS: -Dx\n garbage-first heap   total 8388608K, used 1234567K [0x0000000600000000, 0x0000000800000000)\n"
             "  region size 16384K, 5 young (81920K), 2 survivors (32768K)\n")
        self.assertEqual(P8.ler_heap_usado_kb(j), 1234567)
        self.assertIsNone(P8.ler_heap_usado_kb("nada"))

    def test_contadores_que_tem_de_dar_zero(self):
        z = P8.contadores_nao_zero({"guardas_ilegal": 0, "delegados": 0, "falhas": 2, "fases": 99, "emergencias": 1})
        self.assertEqual(sorted(z), ["emergencias", "falhas"])
        self.assertEqual(P8.contadores_nao_zero({}), {})        # modo desligado: dicionario vazio nao quebra nada

    def test_estado_le_a_linha_das_fotos(self):
        # o texto exato que o ComandoParalelo imprime (revisao da correcao do I1, m-A)
        tmp = tempfile.mkdtemp()
        linha = "  fotos dos invariantes: fases sem conferencia 12; diferencas descontadas 0; escritas de fora (hora anotada) 345\n"
        with mock.patch.object(L.r, "cmd"), mock.patch.object(L.r, "tamanho", return_value=0), mock.patch.object(L.time, "sleep"), mock.patch.object(L, "lido_desde", return_value=linha):
            _, d = L.estado(tmp, 0)
        self.assertEqual((d["sem_conferencia"], d["descontadas"], d["escritas_fora"]), (12, 0, 345))

    def test_fotos_descontadas_tem_de_dar_zero(self):
        f, reg = P8.checar_fotos({"sem_conferencia": 3, "descontadas": 0, "escritas_fora": 9}, "paralelo")
        self.assertEqual(f, [])
        self.assertEqual(reg, {"sem_conferencia": 3, "descontadas": 0, "escritas_fora": 9})
        f, _ = P8.checar_fotos({"sem_conferencia": 3, "descontadas": 2, "escritas_fora": 9}, "paralelo")
        self.assertEqual(len(f), 1)
        self.assertIn("descontadas = 2", f[0])
        self.assertEqual(sorted(P8.contadores_nao_zero({"descontadas": 2, "sem_conferencia": 5, "escritas_fora": 7})), ["descontadas"])

    def test_fotos_sem_a_linha_e_falha_no_paralelo(self):
        f, reg = P8.checar_fotos({"lotes": 3}, "paralelo")        # linha nao lida: nao pode passar em silencio
        self.assertEqual(len(f), 1)
        self.assertIn("nao trouxe a linha", f[0])
        self.assertEqual(P8.checar_fotos({}, "sombra"), ([], {"sem_conferencia": None, "descontadas": None, "escritas_fora": None}))

    def test_resumo_de_regioes_acha_por_coordenada(self):
        regs = [dict(id=3, x0=0, x1=255, z0=3072, z1=3327), dict(id=7, x0=3072, x1=4351, z0=3072, z1=3327)]
        self.assertEqual(P8.id_por_coordenada(regs, 3144, 3200)["id"], 7)
        self.assertIsNone(P8.id_por_coordenada(regs, 9999, 9999))

    def test_andarilhos_ficam_longe_dos_sitios(self):
        self.assertEqual(P8.andarilhos_longe_dos_sitios(P8.ANDARILHOS), [])
        ruim = [("Perto", "linha", 1000, 0, 3500)]          # 300 blocos ao norte do sitio A (secao z 12): junta
        self.assertEqual(P8.andarilhos_longe_dos_sitios(ruim)[0][0], "Perto")
        spawn = [("PertoSpawn", "linha", 500, 1400, 1000)]
        self.assertTrue(P8.andarilhos_longe_dos_sitios(spawn))

    def test_bot_que_caiu(self):
        log = "10:00:00 [SitioA] pos 1 2 3 chunks_recebidos 4\n10:00:15 [SitioA] pos 1 2 3 chunks_recebidos 4\n10:00:15 [SitioB] pos 1 2 3 chunks_recebidos 4\n"
        self.assertFalse(P8.bot_caiu(log, "SitioA", 180, agora_s=10 * 3600 + 60))
        self.assertTrue(P8.bot_caiu(log, "SitioA", 180, agora_s=10 * 3600 + 400))
        self.assertFalse(P8.bot_caiu(log, "NuncaEntrou", 180, agora_s=10 * 3600 + 400))     # nunca entrou: nao e 'caiu' (o preparo cuida)
        self.assertTrue(P8.bot_caiu(log, "SitioB", 180, agora_s=1 * 3600))                   # virada do dia: 23h45 de atraso conta

    def test_varrer_log_por_offset_e_linha_incompleta(self):
        d = tempfile.mkdtemp(prefix="p8log-")
        cl = d + "/console.log"
        l1 = "[10:00:01] [Server thread/ERROR] [Hoshiestar]: [Hoshiestar] [paralelo] algo ruim\n"
        open(cl, "w").write(l1 + "[10:00:02] [Server thread/INFO]: parcial sem quebra de linha")
        c, ns, off = P8.varrer_log(cl, 0)
        self.assertEqual((c["nossa"], len(ns), off), (1, 1, len(l1.encode())))        # a linha incompleta fica para a proxima
        open(cl, "a").write("\n[10:00:03] [Server thread/WARN] [Hoshiestar]: [Hoshiestar] [vigia] TICK LENTO #1\n")
        c, ns, off2 = P8.varrer_log(cl, off)
        self.assertEqual((c["nossa"], c["vigia"], c["linhas"]), (0, 2 - 1, 2))        # so o que veio depois do offset; o aviso do vigia nao e erro nosso
        open(cl, "w").write("x\n")                                                  # arquivo trocado (menor que o offset): recomeca
        c, _, off3 = P8.varrer_log(cl, off2)
        self.assertEqual((c["linhas"], off3), (1, 2))

    def test_yml_por_modo(self):
        d = P8.texto_yml(dict(modo="desligado", threads=3))
        self.assertNotIn("paralelo:", d)
        self.assertIn("parada:", d)
        p = P8.texto_yml(dict(modo="paralelo", threads=3))
        self.assertIn("paralelo:\n  ligado: true\n  modo: paralelo\n", p)
        self.assertIn("threads: 3", p)
        self.assertIn("modo: sombra_ordenada", P8.texto_yml(dict(modo="sombra_ordenada", threads=2)))

    def test_aviso_conhecido_do_boot_nao_conta(self):
        t = ("[23:10:43] [RFB-Main/WARN] [Hoshiestar]: [Hoshiestar] paralelo recusado no boot: fatos do jogo ainda nao conferidos (dimensoes, ...): a coleta roda quando o servidor fica pronto\n"
             "[23:10:44] [RFB-Main/WARN] [Hoshiestar]: [Hoshiestar] paralelo recusado: outro motivo\n")
        c, _ = P8.classificar_log(t)
        self.assertEqual((c["nossa"], c["conhecida"]), (1, 1))

    RELATORIO_VIGIA = (
        "[14:22:58] [Hoshiestar Vigia/WARN] [Hoshiestar]: [Hoshiestar] [vigia] TICK LENTO #7: CONTINUA TRAVADO ha 4144 ms; limite 2000 ms; thread 'Server thread'.\n"
        "  Entidade em atualizacao: nenhuma\n"
        "  Amostra 1 (2136 ms depois do inicio do tick; entidade: nenhuma; tile: nenhum):\n"
        "    at hoshiestar.paralelo.Lote.ticar(Lote.java:179)\n"
        "    at net.minecraft.server.MinecraftServer.run(MinecraftServer.java:737)\n"
        "    at java.base/java.lang.Thread.run(Thread.java:1583)\n"
        "  Amostra 2: pilha igual a anterior\n"
        "  Ticks lentos sem relatorio: 1 (o maior visto: 3000 ms)\n"
        "  Arquivo: /x/vigia-t7.txt\n")

    def test_quadros_dentro_do_relatorio_do_vigia_nao_sao_excecao_nossa(self):
        c, ns = P8.classificar_log(self.RELATORIO_VIGIA)
        self.assertEqual((c["nossa"], c["excecao"], c["vigia"], ns), (0, 0, 1, []))
        # depois do relatorio, uma excecao de verdade com quadro nosso continua contando
        t = self.RELATORIO_VIGIA + ("[14:23:00] [Server thread/ERROR] [Hoshiestar]: [Hoshiestar] [paralelo] emergencia (erro nosso): falha\n"
                                    "java.lang.IllegalStateException: x\n\tat hoshiestar.paralelo.Lote.ticar(Lote.java:179)\n")
        c, _ = P8.classificar_log(t)
        self.assertEqual((c["nossa"], c["excecao"]), (2, 1))

    def test_relatorio_do_vigia_sem_linha_arquivo_acaba_no_proximo_registro(self):
        t = self.RELATORIO_VIGIA.replace("  Arquivo: /x/vigia-t7.txt\n", "") + (
            "[14:23:00] [Server thread/INFO]: algo\n\tat hoshiestar.paralelo.Lote.ticar(Lote.java:1)\n")
        c, _ = P8.classificar_log(t)
        self.assertEqual(c["nossa"], 1)          # o quadro depois do registro novo ja nao e do vigia

    def test_relatorio_do_vigia_partido_entre_duas_leituras(self):
        d = tempfile.mkdtemp(prefix="p8vig-")
        cl = d + "/console.log"
        linhas = self.RELATORIO_VIGIA.splitlines(True)
        open(cl, "w").write("".join(linhas[:4]))                 # corta no meio das amostras
        c1, n1, off = P8.varrer_log(cl, 0)
        open(cl, "a").write("".join(linhas[4:]))
        c2, n2, off2 = P8.varrer_log(cl, off)
        self.assertEqual((c1["nossa"], c2["nossa"], c2["excecao"]), (0, 0, 0))
        self.assertEqual(off2, os.path.getsize(cl))

    def test_vigia_real_do_boot_de_controle(self):
        arq = "/srv/hoshie/passo0/boot-controle/console.log"
        if not os.path.isfile(arq):
            self.skipTest("sem o console real do passo 0")
        c, _, _ = P8.varrer_log(arq, 0)
        self.assertGreater(c["vigia"], 0)
        self.assertEqual(c["nossa"], 0)

    REGIOES_81 = ("  #1 dim 0 x 0..255 z 0..255 | 1 chunks 0 tiles 0 ents | rodada 0.0 ms (p95 0.0) | N 0 | TPS 20.0 | cortada\n"
                  "  #2 dim 0 x 1280..1791 z 0..511 | 81 chunks 5 tiles 0 ents | rodada 1.0 ms (p95 1.0) | N 1 | TPS 20.0 | cortada\n"
                  "  #3 dim 0 x 0..255 z 3072..3327 | 81 chunks 5 tiles 0 ents | rodada 1.0 ms (p95 1.0) | N 1 | TPS 20.0 | cortada\n"
                  "  #4 dim -1 x 0..255 z 0..255 | 3 chunks 0 tiles 0 ents | rodada 0.0 ms (p95 0.0) | N 0 | TPS 20.0 | cortada\n")

    def test_visao_ignora_a_regiao_so_do_chunk_0_0(self):
        ok, conf, ign, sem = L.avaliar_visao(self.REGIOES_81, 4)
        self.assertTrue(ok)
        self.assertEqual((conf, sem), ([(2, 81), (3, 81)], []))
        self.assertEqual(ign, [(1, 1, "so o chunk (0,0)")])          # a regiao 4 e de outra dimensao: nem aparece

    def test_visao_continua_falhando_nos_casos_errados(self):
        self.assertFalse(L.avaliar_visao(self.REGIOES_81, 5)[0])          # visao 5 espera 121: nenhuma regiao tem
        ruim = self.REGIOES_81.replace("| 81 chunks 5 tiles 0 ents | rodada 1.0 ms (p95 1.0) | N 1 | TPS 20.0 | cortada\n  #3", "| 25 chunks 5 tiles 0 ents | rodada 1.0 ms (p95 1.0) | N 1 | TPS 20.0 | cortada\n  #3")
        ok, conf, _, _ = L.avaliar_visao(ruim, 4)
        self.assertFalse(ok)                                                # uma regiao com bot e menos de 81: falha de verdade
        self.assertIn((2, 25), conf)
        self.assertFalse(L.avaliar_visao("nada\n", 4)[0])                  # sem linha nenhuma: nao passa

    def test_visao_so_as_regioes_com_bot(self):
        ok, conf, ign, sem = L.avaliar_visao(self.REGIOES_81, 4, bots=[(1500, 100), (100, 3200)])
        self.assertEqual((ok, conf, sem), (True, [(2, 81), (3, 81)], []))
        ok, conf, ign, sem = L.avaliar_visao(self.REGIOES_81, 4, bots=[(1500, 100)])
        self.assertEqual((ok, conf, [i[0] for i in ign]), (True, [(2, 81)], [1, 3]))
        ok, _, _, sem = L.avaliar_visao(self.REGIOES_81, 4, bots=[(1500, 100), (9000, 9000)])    # regiao do bot fora da lista: nao conferido
        self.assertEqual((ok, sem), (False, [(9000, 9000)]))

    def test_resposta_de_comando_nao_conta_como_erro_nosso(self):
        t = ("[16:20:00] [Server thread/INFO] [STDOUT]: [org.bukkit.craftbukkit.v1_7_R4.command.CraftConsoleCommandSender:sendRawMessage:26]: "
             "falhas na fase 0; invariantes da fase quebrados 0; emergencias (erro nosso) 0; lotes descartados 0\n")
        c, _ = P8.classificar_log(t)
        self.assertEqual(c["nossa"], 0)

    def test_histograma(self):
        h = (" num     #instances         #bytes  class name (module)\n-------------------------------------------------------\n"
             "   1:       100000      800000000  [B (java.base@21)\n   2:        50000       12000000  java.lang.String (java.base@21)\nTotal       150000      812000000\n")
        vivos, inst, topo = P8.ler_histograma(h)
        self.assertEqual((vivos, inst, topo[0]), (812000000, 150000, ("[B (java.base@21)", 100000, 800000000)))
        self.assertEqual(P8.ler_histograma("nada")[0], None)

    def test_rotulos_dos_periodos(self):
        self.assertEqual([P8.Driver.rotulo_do_periodo(k, 7200) for k in (0, 1, 12)], ["t0", "h02", "h24"])
        self.assertEqual(P8.Driver.rotulo_do_periodo(2, 180), "m006")
        self.assertEqual(P8.inclinacao([0, 1, 2], [10, 20, 30]), 10.0)
        self.assertIsNone(P8.inclinacao([1], [1]))


if __name__ == "__main__":
    unittest.main(verbosity=2)
