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


if __name__ == "__main__":
    unittest.main(verbosity=2)
