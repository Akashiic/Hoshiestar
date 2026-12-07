#!/usr/bin/env python3
"""Teste isolado (sem servidor, sem mundo de verdade) da CARGA SINTETICA das 24 h (decisao 50): p8_carga.py e o que o p8_24h.py faz com ela.

  python3 -I src/test/paralelo/ferramentas/p8_teste_carga.py        (saida 0 = passou)

Cobre: a escolha de posicao (>= 5 secoes de sitios, spawn, rotas e entre as bases; deterministica; erro quando nao ha lugar ou a base nao cabe
na janela do bot), os comandos (itens por id NUMERICO, D-59; totais por kit; cubos de energia isolados), a leitura dos ids dos canos, o envio em
blocos, a leitura das respostas, a contagem offline sobre um .mca montado aqui, as regras de conservacao (minerio+lingote, carvao so cai, resto
igual), o criterio 'conjunto elegivel' (4, 4, 132), as regioes novas da carga, as opcoes (--sem-carga), o preparo UMA vez e retomavel e o resumo.
O que so um boot prova (bots entram, chunks carregam, setblock coloca, o conjunto elegivel se mantem) fica no relatorio."""
import json
import os
import struct
import sys
import tempfile
import unittest
import zlib
from unittest import mock
import warnings

warnings.simplefilter("ignore")
tempfile.tempdir = os.path.join(os.environ.get("HOSHIE_SCRATCH", "/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad"), "tmp")
os.makedirs(tempfile.tempdir, exist_ok=True)
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
os.environ.setdefault("P7_SAIDA", tempfile.mkdtemp(prefix="p8teste-"))
import p8_24h as P8  # noqa: E402
import p8_carga as CG  # noqa: E402

PONTOS = [(s[1], s[2]) for s in P8.sites.SITIOS] + [P8.SPAWN]
ROTAS = [P8.caixa_da_rota(sp, i) for i, sp in enumerate(P8.ANDARILHOS)]


def secoes_da_pegada(pg):
    return range(pg[0] >> 8, (pg[2] >> 8) + 1), range(pg[1] >> 8, (pg[3] >> 8) + 1)


def distancia_independente(pg, ponto):
    """Distancia em secoes entre uma pegada e um ponto, sem a funcao do driver: a regra escrita a mao (secao = bloco >> 8)."""
    xs, zs = secoes_da_pegada(pg)
    px, pz = ponto[0] >> 8, ponto[1] >> 8
    return max(min(abs(px - x) for x in xs), min(abs(pz - z) for z in zs))


# ------------------------------------------------------------------------------------------------- NBT/.mca minimos para montar um mundo de teste
def _nome(s):
    b = s.encode()
    return struct.pack(">H", len(b)) + b


def nbt(v):
    """(tipo, bytes do payload) de um valor Python: dict -> compound, list -> lista, ('s', n) short, ('b', n) byte, ('d', x) double, int, str."""
    if isinstance(v, dict):
        out = b""
        for k, x in v.items():
            t, p = nbt(x)
            out += bytes([t]) + _nome(k) + p
        return 10, out + b"\x00"
    if isinstance(v, list):
        if not v:
            return 9, bytes([10]) + struct.pack(">i", 0)
        ts = [nbt(x) for x in v]
        return 9, bytes([ts[0][0]]) + struct.pack(">i", len(v)) + b"".join(p for _, p in ts)
    if isinstance(v, tuple):
        k, n = v
        t, fmt = {"s": (2, ">h"), "b": (1, ">b"), "d": (6, ">d")}[k]
        return t, struct.pack(fmt, n)
    if isinstance(v, int):
        return 3, struct.pack(">i", v)
    if isinstance(v, str):
        return 8, _nome(v)
    raise TypeError(v)


def escrever_mca(pasta_mundo, rx, rz, chunks):
    """chunks: [(cx, cz, {'TileEntities': [...], 'Entities': [...]})] -> pasta_mundo/region/r.rx.rz.mca (zlib, um setor por chunk)."""
    os.makedirs(pasta_mundo + "/region", exist_ok=True)
    cab, corpo, setor = bytearray(4096), b"", 2
    for cx, cz, lv in chunks:
        t, p = nbt({"Level": dict(lv, xPos=cx, zPos=cz)})
        raw = bytes([t]) + _nome("") + p
        z = zlib.compress(raw)
        dado = struct.pack(">IB", len(z) + 1, 2) + z
        dado += b"\x00" * (-len(dado) % 4096)
        i = (cx & 31) + (cz & 31) * 32
        struct.pack_into(">I", cab, 4 * i, (setor << 8) | (len(dado) // 4096))
        corpo += dado
        setor += len(dado) // 4096
    open(pasta_mundo + "/region/r.%d.%d.mca" % (rx, rz), "wb").write(bytes(cab) + bytes(4096) + corpo)


def item(slot, iid, n):
    return {"Slot": ("b", slot), "id": ("s", iid), "Count": ("b", n), "Damage": ("s", 0)}


def bau(x, y, z, itens):
    return {"id": "Chest", "x": x, "y": y, "z": z, "Items": [item(i, iid, n) for i, (iid, n) in enumerate(itens)]}


class TesteEscolhaDePosicao(unittest.TestCase):
    def test_longe_de_tudo_pelas_duas_contas(self):
        pos = CG.escolher_posicoes(4, 2, PONTOS, ROTAS, P8.distancia_em_secoes)
        self.assertEqual([p["nome"] for p in pos], ["CargaA", "CargaB", "CargaC", "CargaD"])
        for i, p in enumerate(pos):
            pg = p["pegada"]
            for q in PONTOS:                                   # conta escrita a mao, sem a funcao do driver
                self.assertGreaterEqual(distancia_independente(pg, q), CG.MINIMO_SECOES, (p["nome"], q))
            for rt in ROTAS:
                for c in CG.cantos(pg):
                    self.assertGreaterEqual(P8.distancia_em_secoes(rt, c), CG.MINIMO_SECOES, (p["nome"], rt))
                self.assertTrue(pg[3] < rt[1] - 5 * 256 or pg[1] > rt[3] + 5 * 256 or pg[2] < rt[0] - 5 * 256 or pg[0] > rt[2] + 5 * 256)
            for q in pos[:i]:
                self.assertGreaterEqual(max(abs((pg[0] >> 8) - (q["pegada"][0] >> 8)), abs((pg[1] >> 8) - (q["pegada"][1] >> 8))), CG.MINIMO_SECOES)

    def test_deterministica_e_a_do_driver_aceita(self):
        a = CG.escolher_posicoes(3, 2, PONTOS, ROTAS, P8.distancia_em_secoes)
        b = CG.escolher_posicoes(3, 2, PONTOS, ROTAS, P8.distancia_em_secoes)
        self.assertEqual(a, b)
        self.assertEqual(CG.escolher_posicoes(2, 2, PONTOS, ROTAS, P8.distancia_em_secoes), a[:2])      # pedir menos nao muda as primeiras

    def test_o_bot_cobre_a_base_inteira_com_visao_4(self):
        for k in (1, 2, 3, 4):
            for p in CG.escolher_posicoes(1, k, PONTOS, ROTAS, P8.distancia_em_secoes):
                self.assertTrue(CG.cabe_na_janela(p["caixa"], p["bot"], 4), (k, p))
                # fora da base (o bot nao fica dentro dos blocos) e a menos de uma janela de chunks
                self.assertGreater(p["bot"][1], p["caixa"][3])

    def test_erro_quando_nao_ha_lugar(self):
        with self.assertRaises(ValueError) as e:
            CG.escolher_posicoes(2, 2, PONTOS, ROTAS, lambda caixa, ponto: 0)       # tudo "perto de tudo"
        self.assertIn("posicoes", str(e.exception))
        with self.assertRaises(ValueError):
            CG.escolher_posicoes(9, 2, PONTOS, ROTAS, P8.distancia_em_secoes)       # so ha 8 nomes
        with self.assertRaises(ValueError):
            CG.escolher_posicoes(0, 2, PONTOS, ROTAS, P8.distancia_em_secoes)

    def test_nao_cabe_na_janela(self):
        with mock.patch.object(CG, "RAIO_JANELA", 0):
            with self.assertRaises(ValueError) as e:
                CG.escolher_posicoes(1, 2, PONTOS, ROTAS, P8.distancia_em_secoes)
            self.assertIn("nao cabe", str(e.exception))

    def test_violacoes_apontam_o_que_esta_perto(self):
        pg = (3100, 3100, 3140, 3140)            # em cima do sitio E1 (3144, 3200)
        v = CG.violacoes_de_distancia(pg, PONTOS, ROTAS, [], P8.distancia_em_secoes)
        self.assertTrue(any(t == "ponto" for t, _, _ in v))
        outra = (0, 0, 40, 40)
        self.assertTrue(CG.violacoes_de_distancia((600, 0, 640, 40), [], [], [outra], P8.distancia_em_secoes))       # 2 secoes da outra base
        self.assertEqual(CG.violacoes_de_distancia((3000, 0, 3040, 40), [], [], [outra], P8.distancia_em_secoes), [])


class TestePlano(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.pos = CG.escolher_posicoes(2, 2, PONTOS, ROTAS, P8.distancia_em_secoes)
        cls.plano = CG.plano_da_carga(cls.pos, 2, CG.cs.PIPE_ID_PADRAO)
        cls.cmds = [c for b in cls.plano["bases"] for c in b["comandos"]]

    def test_nenhum_item_por_nome(self):
        self.assertEqual(CG.comandos_com_id_por_nome(self.cmds), [])
        self.assertEqual(CG.comandos_com_id_por_nome(['setblock 1 4 1 minecraft:chest 2 replace {Items:[{Slot:0b,id:"minecraft:iron_ore",Count:64b,Damage:0s}]}']), ['setblock 1 4 1 minecraft:chest 2 replace {Items:[{Slot:0b,id:"minecraft:iron_ore",Count:64b,Damage:0s}]}'])
        self.assertNotIn("pipeId", "".join(CG.comandos_com_id_por_nome(self.cmds)))

    def test_itens_voltam_ao_original_depois_de_montar(self):
        self.assertIn('id:"minecraft:iron_ore"', CG.cs.ITENS_BAU)          # o modulo e compartilhado: nao pode ficar trocado
        self.assertIn('id:"minecraft:coal"', CG.cs.FORNALHA_NBT)
        self.assertIn('id:"minecraft:cobblestone"', CG.cs.ITENS_BAU_PIPE)

    def test_totais_por_kit(self):
        e = self.plano["esperado_itens"]
        self.assertEqual(e, {"15:0": 2 * 2 * 1152, "263:0": 2 * 2 * 192, "4:0": 2 * 2 * 256})       # 2 bases x 2 kits

    def test_comandos_dentro_da_caixa_e_sem_sobrepor_a_outra_base(self):
        for b in self.plano["bases"]:
            x0, z0, x1, z1 = b["caixa"]
            for c in b["comandos"]:
                p = c.split()
                self.assertTrue(x0 <= int(p[1]) <= x1 and z0 <= int(p[3]) <= z1, c)
        a, b = self.plano["bases"]
        self.assertTrue(a["caixa"][2] < b["caixa"][0] or b["caixa"][2] < a["caixa"][0] or a["caixa"][3] < b["caixa"][1] or b["caixa"][3] < a["caixa"][1])

    def test_cubos_de_energia_isolados(self):
        for b in self.plano["bases"]:
            self.assertEqual(len(b["energia_pontos"]), 2)
            for (x, y, z) in b["energia_pontos"]:
                com = [c for c in b["comandos"] if c.startswith("setblock %d %d %d Mekanism:EnergyCube" % (x, y, z))]
                self.assertEqual(len(com), 1)
                self.assertIn("electricityStored:1000000.0d", com[0])
                # nenhum outro bloco da base a menos de 2 blocos (cubo isolado: nao recebe nem manda energia)
                for c in b["comandos"]:
                    q = c.split()
                    if (int(q[1]), int(q[2]), int(q[3])) != (x, y, z):
                        self.assertGreater(max(abs(int(q[1]) - x), abs(int(q[2]) - y), abs(int(q[3]) - z)), 1, c)
        r = CG.resumo_do_plano(self.plano, "teste")
        self.assertEqual(r["energia_esperada"], 4 * 1000000.0)
        self.assertNotIn("comandos", r["bases"][0])
        self.assertEqual(r["bases"][0]["n_comandos"], len(self.plano["bases"][0]["comandos"]))
        json.dumps(r)

    def test_ids_dos_canos(self):
        mapa = {7416: "BuildCraft|Transport:item.buildcraftPipe.pipeitemswood", 7418: "BuildCraft|Transport:item.buildcraftPipe.pipeitemscobblestone", 5: "x"}
        with mock.patch.object(CG.N, "mapa_itens", return_value=mapa):
            self.assertEqual(CG.ler_ids_pipes("/x"), ({"madeira": 7416, "pedra_cobble": 7418}, "lidos do level.dat do mundo base"))
        mapa2 = dict(mapa)
        mapa2[9001] = mapa2.pop(7416)
        with mock.patch.object(CG.N, "mapa_itens", return_value=mapa2):
            ids, o = CG.ler_ids_pipes("/x")
            self.assertEqual((ids["madeira"], ids["pedra_cobble"]), (9001, 7418))
        with mock.patch.object(CG.N, "mapa_itens", return_value={1: "a"}):
            ids, o = CG.ler_ids_pipes("/x")
            self.assertEqual(ids, CG.cs.PIPE_ID_PADRAO)
            self.assertTrue(o.startswith("padrao"))
        with mock.patch.object(CG.N, "mapa_itens", side_effect=OSError("sem level.dat")):
            self.assertTrue(CG.ler_ids_pipes("/x")[1].startswith("padrao"))

    def test_ids_diferentes_vao_para_os_canos(self):
        um = CG.escolher_posicoes(1, 1, PONTOS, ROTAS, P8.distancia_em_secoes)
        plano = CG.plano_da_carga(um, 1, {"madeira": 111, "pedra_cobble": 222})
        txt = " ".join(plano["bases"][0]["comandos"])
        self.assertIn("{pipeId:111}", txt)
        self.assertIn("{pipeId:222}", txt)


class TesteEnvioELeitura(unittest.TestCase):
    def test_blocos_de_40(self):
        env, dorm = [], []
        CG.enviar_em_blocos("/copia", ["c%d" % i for i in range(90)], lambda cp, t: env.append((cp, t)), dorm.append)
        self.assertEqual([len(t.split("\n")) for _, t in env], [40, 40, 10])
        self.assertEqual(dorm, [1.0, 1.0, 1.0])
        self.assertEqual(env[0][1].split("\n")[0], "c0")
        self.assertEqual(env[2][1].split("\n")[-1], "c89")

    def test_chunk_carregado_ou_nao(self):
        self.assertFalse(CG.chunk_respondeu_carregado("[10:00:00] [Server thread/INFO]: Cannot place block outside of the world"))
        self.assertTrue(CG.chunk_respondeu_carregado("[10:00:00] [Server thread/INFO]: Block placed"))
        self.assertTrue(CG.chunk_respondeu_carregado("[10:00:00] [Server thread/INFO]: The block couldn't be placed"))
        self.assertIsNone(CG.chunk_respondeu_carregado("[10:00:00] nada ainda"))

    def test_respostas(self):
        self.assertEqual(CG.contar_respostas("Block placed\nBlock placed\nThe block couldn't be placed\nx\n"), (2, 1))

    def test_motivos(self):
        l = ["  8240x  G3: tile de classe nao liberada: net.minecraft.tileentity.TileEntityMobSpawner  (ex.: 1283, -57, 89)",
             "  3227x  G1: chunk nao carregado nos 3x3 em volta de um tile  (ex.: 4173, 4, -3203)", "lixo"]
        self.assertEqual(CG.ler_motivos(l), [(8240, "G3: tile de classe nao liberada: net.minecraft.tileentity.TileEntityMobSpawner", (1283, -57, 89)),
                                              (3227, "G1: chunk nao carregado nos 3x3 em volta de um tile", (4173, 4, -3203))])


class TesteContagemOffline(unittest.TestCase):
    def mundo(self):
        d = tempfile.mkdtemp(prefix="p8mundo-")
        # base em x -1424..-1394, z -1421..-1399: chunks x -90..-88, z -89..-88, todos no arquivo r.-3.-3
        escrever_mca(d, -3, -3, [
            (-89, -89, {"TileEntities": [bau(-1424, 8, -1421, [(15, 64), (15, 64), (265, 10)]), bau(-1420, 8, -1421, [(263, 64)])]}),
            (-89, -88, {"TileEntities": [bau(-1424, 4, -1399, [(4, 5)]),                                  # dentro; e ponto de energia, mas sem energia no NBT
                                         {"id": "EnergyCube", "x": -1420, "y": 4, "z": -1399, "electricityStored": ("d", 1000000.0)}]}),   # ponto de energia
            (-88, -89, {"TileEntities": [bau(-1000, 8, -1400, [(15, 99)])]})])                           # fora da caixa da base: nao conta
        return d

    BASES = [dict(nome="CargaA", caixa=[-1424, -1421, -1394, -1399], bot=[-1409, -1393], energia_pontos=[[-1424, 4, -1399], [-1420, 4, -1399]])]

    def test_conta_so_a_caixa_e_a_energia_so_dos_pontos(self):
        d = self.mundo()
        r = CG.contar_carga(d, self.BASES)
        self.assertEqual(r["carga_mapa"], {"15:0": 128, "265:0": 10, "263:0": 64, "4:0": 5})
        self.assertEqual(r["carga_itens"], 207)
        self.assertEqual(r["carga_tiles"], 4)                      # o bau de x=-1000 esta fora
        self.assertEqual(r["carga_energia"], 1000000.0)
        self.assertEqual((r["carga_energia_lidos"], r["carga_energia_pontos"]), (1, 2))      # um cubo sem energia no NBT: nao lido
        self.assertEqual(r["carga_chao"], 0)
        self.assertEqual(r["carga_chunks"], 3)

    def test_item_no_chao_dentro_e_fora(self):
        d = tempfile.mkdtemp(prefix="p8mundo-")
        ents = [{"id": "Item", "Pos": [("d", -1423.5), ("d", 4.0), ("d", -1420.5)], "Item": {"id": ("s", 265), "Count": ("b", 3), "Damage": ("s", 0)}},
                {"id": "Item", "Pos": [("d", -1390.5), ("d", 4.0), ("d", -1420.5)], "Item": {"id": ("s", 265), "Count": ("b", 50), "Damage": ("s", 0)}}]
        escrever_mca(d, -3, -3, [(-89, -89, {"TileEntities": [], "Entities": ents})])
        r = CG.contar_carga(d, self.BASES)
        self.assertEqual((r["carga_chao"], r["carga_mapa"]), (1, {"265:0": 3}))

    def test_tile_e_item_abaixo_da_superficie_nao_entram(self):
        d = tempfile.mkdtemp(prefix="p8mundo-")
        fundo = {"id": "Item", "Pos": [("d", -1423.5), ("d", -57.0), ("d", -1420.5)], "Item": {"id": ("s", 265), "Count": ("b", 9), "Damage": ("s", 0)}}
        escrever_mca(d, -3, -3, [(-89, -89, {"TileEntities": [bau(-1424, 8, -1421, [(15, 64)]), bau(-1424, -57, -1421, [(265, 99), (263, 99)])], "Entities": [fundo]})])
        r = CG.contar_carga(d, self.BASES)
        self.assertEqual((r["carga_mapa"], r["carga_tiles"], r["carga_chao"]), ({"15:0": 64}, 1, 0))      # masmorra em y -57 sob a base: fora da conta

    def test_mundo_sem_arquivo_da_regiao(self):
        d = tempfile.mkdtemp(prefix="p8mundo-")
        r = CG.contar_carga(d, self.BASES)
        self.assertEqual((r["carga_itens"], r["carga_tiles"], r["carga_energia"], r["carga_chunks"]), (0, 0, 0, 0))

    def test_mundo_base_ja_tem_tile_na_janela(self):
        d = self.mundo()
        r = CG.tiles_do_mundo_base_na_janela(d, self.BASES)
        self.assertEqual(r["CargaA"][1], 5)
        self.assertEqual(CG.tiles_do_mundo_base_na_janela(tempfile.mkdtemp(prefix="p8mundo-"), self.BASES), {"CargaA": (0, 0)})


class TesteConservacao(unittest.TestCase):
    A = {"15:0": 100, "265:0": 0, "263:0": 50, "4:0": 256}

    def test_fundicao_e_queima_estao_certas(self):
        b = {"15:0": 60, "265:0": 40, "263:0": 47, "4:0": 256}
        c = CG.comparar_mapas(self.A, b)
        self.assertEqual((c["par"], c["carvao"], c["resto"]), (0, -3, {}))
        self.assertTrue(CG.conserva(c))

    def test_perda_de_minerio_ganho_de_carvao_e_item_novo_falham(self):
        self.assertFalse(CG.conserva(CG.comparar_mapas(self.A, {"15:0": 60, "265:0": 39, "263:0": 50, "4:0": 256})))
        self.assertFalse(CG.conserva(CG.comparar_mapas(self.A, {"15:0": 100, "265:0": 0, "263:0": 51, "4:0": 256})))
        c = CG.comparar_mapas(self.A, {"15:0": 100, "265:0": 0, "263:0": 50, "4:0": 255, "331:0": 1})
        self.assertEqual(c["resto"], {"4:0": -1, "331:0": 1})
        self.assertFalse(CG.conserva(c))

    def test_carvao_vegetal_conta_como_combustivel(self):
        self.assertTrue(CG.conserva(CG.comparar_mapas({"263:0": 10}, {"263:1": 9})))

    def test_montagem_contra_o_plano(self):
        esperado = {"15:0": 100, "263:0": 50, "4:0": 256}
        self.assertTrue(CG.confere_montagem({"15:0": 70, "265:0": 30, "263:0": 48, "4:0": 256}, esperado)[0])
        self.assertFalse(CG.confere_montagem({"15:0": 0, "263:0": 0, "4:0": 0}, esperado)[0])           # baus vazios (D-59 nao aplicado)
        self.assertFalse(CG.confere_montagem({"15:0": 100, "263:0": 0, "4:0": 256}, esperado)[0])        # fornalha sem combustivel
        self.assertFalse(CG.confere_montagem({"15:0": 90, "263:0": 50, "4:0": 256}, esperado)[0])        # faltou minerio

    CARGA = dict(bases=[1], esperado_itens={"15:0": 100, "263:0": 50, "4:0": 256})

    def foto(self, rot, ore, ing, carv, pedra=256, en=2000000.0, lidos=2):
        return dict(rot=rot, carga_mapa={"15:0": ore, "265:0": ing, "263:0": carv, "4:0": pedra}, carga_energia=en, carga_energia_lidos=lidos,
                    carga_energia_pontos=2, carga_tiles=400, carga_chao=0)

    def test_avaliar_serie_que_passa(self):
        fs = [self.foto("t0", 100, 0, 50), self.foto("h02", 40, 60, 44), self.foto("h04", 0, 100, 44), self.foto("final", 0, 100, 40)]
        r = {n: ok for n, ok, _ in CG.avaliar_carga(fs, self.CARGA)}
        self.assertEqual(r["carga montada como planejado"], True)
        self.assertEqual(r["carga em serie: itens"], True)
        self.assertEqual(r["carga em serie: energia (cubos isolados)"], True)
        self.assertIsNone(r["tiles e chao da carga (registro)"])

    def test_avaliar_detecta_perda_no_meio(self):
        fs = [self.foto("t0", 100, 0, 50), self.foto("h02", 40, 59, 44), self.foto("h04", 0, 100, 44)]
        r = {n: ok for n, ok, _ in CG.avaliar_carga(fs, self.CARGA)}
        self.assertFalse(r["carga em serie: itens"])

    def test_avaliar_carvao_que_sobe_entre_fotos_falha(self):
        fs = [self.foto("t0", 100, 0, 50), self.foto("h02", 100, 0, 40), self.foto("h04", 100, 0, 45)]
        r = {n: ok for n, ok, _ in CG.avaliar_carga(fs, self.CARGA)}
        self.assertFalse(r["carga em serie: itens"])

    def test_avaliar_energia(self):
        fs = [self.foto("t0", 100, 0, 50), self.foto("h02", 100, 0, 50, en=1999999.0)]
        self.assertFalse({n: ok for n, ok, _ in CG.avaliar_carga(fs, self.CARGA)}["carga em serie: energia (cubos isolados)"])
        fs = [self.foto("t0", 100, 0, 50, en=0.0, lidos=0), self.foto("h02", 100, 0, 50, en=0.0, lidos=0)]
        r = {n: ok for n, ok, _ in CG.avaliar_carga(fs, self.CARGA)}
        self.assertIsNone(r["carga em serie: energia (cubos isolados)"])          # nao semeada: informativo, nao falha nem passa em silencio
        fs = [self.foto("t0", 100, 0, 50, en=1000000.0, lidos=1)]
        self.assertIsNone({n: ok for n, ok, _ in CG.avaliar_carga(fs, self.CARGA)}["carga em serie: energia (cubos isolados)"])    # leu 1 de 2 cubos

    def test_avaliar_sem_leitura_e_sem_carga(self):
        self.assertEqual(CG.avaliar_carga([dict(rot="t0")], self.CARGA)[0][1], False)
        self.assertEqual(CG.avaliar_carga([dict(rot="t0")], None), [])
        fs = [self.foto("t0", 100, 0, 50), dict(rot="h02")]
        r = {n: ok for n, ok, _ in CG.avaliar_carga(fs, self.CARGA)}
        self.assertFalse(r["carga em serie: itens"])             # uma foto sem a contagem nao passa em silencio

    def test_montagem_com_base_nao_colocada_falha(self):
        c = dict(self.CARGA, montagem=dict(nao_colocados_bases=["CargaB"]))
        self.assertFalse(CG.avaliar_carga([self.foto("t0", 100, 0, 50)], c)[0][1])

    def test_final_contra_religar(self):
        cf = dict(carga_mapa={"15:0": 0, "265:0": 100, "263:0": 40}, carga_tiles=400)
        cr = dict(carga_mapa={"15:0": 0, "265:0": 100, "263:0": 39}, carga_tiles=400)
        self.assertTrue(CG.comparar_cargas_final_religar(cf, cr)[0])
        cr["carga_mapa"]["265:0"] = 99
        self.assertFalse(CG.comparar_cargas_final_religar(cf, cr)[0])
        self.assertIsNone(CG.comparar_cargas_final_religar(cf, {}))
        self.assertIsNone(CG.comparar_cargas_final_religar(None, cr))


class TesteConjuntoElegivel(unittest.TestCase):
    def test_4_4_132(self):
        c = CG.conferir_conjunto(dict(elegiveis=4, lotes=4, tiles_lote=132), "paralelo")
        self.assertTrue(c["ok"])
        for d in (dict(elegiveis=5, lotes=4, tiles_lote=132), dict(elegiveis=4, lotes=3, tiles_lote=132), dict(elegiveis=4, lotes=4, tiles_lote=156),
                  dict(elegiveis=4, lotes=4), {}):
            c = CG.conferir_conjunto(d, "paralelo")
            self.assertFalse(c["ok"], d)
            self.assertIn("esperado (4, 4, 132)", c["msg"])

    def test_fora_do_paralelo_nao_se_aplica(self):
        self.assertIsNone(CG.conferir_conjunto(dict(elegiveis=4), "sombra")["ok"])
        self.assertIsNone(CG.conferir_conjunto({}, "desligado")["ok"])


class TesteRegioesDaCarga(unittest.TestCase):
    ANTES = [dict(id=1, x0=1280, x1=1791, z0=0, z1=511, chunks=257, tiles=296), dict(id=4, x0=0, x1=255, z0=3072, z1=3327, chunks=81, tiles=36)]
    BASES = [dict(nome="CargaA", centro=[-1408, -1408], caixa=[-1424, -1421, -1394, -1399]), dict(nome="CargaB", centro=[-1408, 1664], caixa=[-1424, 1651, -1394, 1673])]
    D0 = dict(elegiveis=4, com_tile=8, tiles_fase=132, lotes=4, tiles_lote=132)

    def depois(self):
        return self.ANTES + [dict(id=9, x0=-1536, x1=-1281, z0=-1536, z1=-1281, chunks=81, tiles=420),
                             dict(id=10, x0=-1536, x1=-1281, z0=1536, z1=1791, chunks=81, tiles=420)]

    def test_regioes_novas_em_serie_provado_e_inferido(self):
        motivos = [(900, "G3: tile de classe nao liberada: mekanism.TileEntityEnergyCube", (-1424, 4, -1419))]
        r = CG.registro_regioes_carga(self.BASES, self.ANTES, self.depois(), self.D0, dict(self.D0, com_tile=10), motivos)
        a, b = r["por_base"]
        self.assertEqual((a["regiao"], a["nova"], a["serie"]), (9, True, True))
        self.assertIn("provado", a["como"])
        self.assertEqual((b["regiao"], b["nova"], b["serie"]), (10, True, None))
        self.assertIn("inferido", b["como"])
        self.assertEqual((r["regioes_novas"], r["alertas"]), (2, []))

    def test_conjunto_mudou_nao_e_serie(self):
        r = CG.registro_regioes_carga(self.BASES, self.ANTES, self.depois(), self.D0, dict(self.D0, com_tile=10, elegiveis=5), [])
        self.assertEqual([b["serie"] for b in r["por_base"]], [False, False])
        self.assertTrue(any("NAO" in a for a in r["alertas"]))

    def test_regiao_que_juntou_com_uma_antiga_e_regiao_que_nao_apareceu(self):
        dep = self.ANTES + [dict(id=9, x0=-1536, x1=1500, z0=-1536, z1=100, chunks=900, tiles=420)]        # esticou ate a regiao do spawn (z 0..511)
        r = CG.registro_regioes_carga(self.BASES, self.ANTES, dep, self.D0, dict(self.D0, com_tile=9), [])
        self.assertFalse(r["por_base"][0]["nova"])
        self.assertIsNone(r["por_base"][1]["regiao"])
        self.assertTrue(any("juntou" in a for a in r["alertas"]))
        self.assertTrue(any("nao apareceu" in a for a in r["alertas"]))

    def test_contagem_de_regioes_com_tile(self):
        r = CG.registro_regioes_carga(self.BASES, self.ANTES, self.depois(), self.D0, dict(self.D0, com_tile=8), [])
        self.assertTrue(any("regioes com tile" in a for a in r["alertas"]))


class TesteOpcoes(unittest.TestCase):
    def params(self, *args):
        return P8.montar_parametros(P8.criar_parser().parse_args(["/saida", "--jar", "j", "--copia", "c", "--base", "b"] + list(args)))

    def test_ligada_por_padrao_e_sem_carga_desliga(self):
        self.assertEqual(self.params()["carga"], dict(ligada=True, bases=2, kits=2))
        self.assertFalse(self.params("--sem-carga")["carga"]["ligada"])
        self.assertFalse(self.params("--carga-bases", "0")["carga"]["ligada"])
        self.assertEqual(self.params("--carga-bases", "3", "--carga-kits", "1")["carga"], dict(ligada=True, bases=3, kits=1))
        with self.assertRaises(SystemExit):
            P8.criar_parser().parse_args(["/saida", "--carga-bases", "99"])


def novo_driver(carga=True):
    d = tempfile.mkdtemp(prefix="p8drv-")
    base = tempfile.mkdtemp(prefix="p8base-")
    P = dict(jar="j", copia=d + "/copia", base=base, modo="paralelo", threads=3, visao=4, andarilhos=4, velocidade=8.0,
             carga=dict(ligada=carga, bases=2, kits=2), duracao_s=60, intervalo_s=30, religar=False, min_disco_gib=0.0, memoria="1G", raiz="/x")
    os.makedirs(P["copia"])
    dr = P8.Driver(P, d + "/saida")
    dr.est = dict(versao=1, fase="preparando", params=P, alertas=[], falhas=[], grupos={})
    dr.salvar()
    return dr


class TesteJfrJuntoComAJvm(unittest.TestCase):
    """Degrau C, passo 2: o JFR liga na linha de comando da JVM (nunca spark; nunca JFR.start com o servidor rodando)."""

    def test_linha_da_opcao(self):
        o = P8.opcao_jfr_na_jvm("/s/jfr/p8-final.jfr", "800m", "26h")
        self.assertTrue(o.startswith("-XX:StartFlightRecording=name=p8,settings=default,disk=true,maxsize=800m,maxage=26h,dumponexit=true,"))
        self.assertIn("filename=/s/jfr/p8-final.jfr", o)
        self.assertTrue(o.endswith("jdk.ThreadSleep#enabled=false"))
        self.assertNotIn(" ", o)
        self.assertIsNone(P8.opcao_jfr_na_jvm("/pasta com espaco/p8.jfr", "800m", "26h"))        # JAVA_TOOL_OPTIONS quebraria
        self.assertIsNone(P8.opcao_jfr_na_jvm("/a,b/p8.jfr", "800m", "26h"))

    def test_props_levam_a_opcao_e_o_flag_desliga(self):
        dr = novo_driver()
        self.assertIn(P8.opcao_jfr_na_jvm(dr.saida + "/jfr/p8-final.jfr", "800m", "26h"), dr.props())
        self.assertEqual(dr.props()[0], "-Dhoshiestar.orcamento.teste=true")
        dr.P["jfr_depois"] = True
        self.assertFalse([p for p in dr.props() if "FlightRecording" in p])

    def test_jfr_inicia_confere_e_nao_inicia(self):
        dr = novo_driver()
        chamadas = []

        def jcmd(pid, *a, **k):
            chamadas.append(a[0])
            return 0, "Recording 1: name=p8 (running)\n"
        with mock.patch.object(P8, "jcmd", side_effect=jcmd), mock.patch.object(dr, "pid", return_value=123):
            dr.jfr_inicia()
        self.assertEqual(chamadas, ["JFR.check"])
        self.assertTrue(dr.est["jfr"]["junto_com_a_jvm"])
        self.assertEqual(dr.est["alertas"], [])
        chamadas.clear()
        dr.P.update(jfr_depois=True, jfr_max="800m", jfr_idade="26h")        # o modo antigo continua existindo
        with mock.patch.object(P8, "jcmd", side_effect=jcmd), mock.patch.object(dr, "pid", return_value=123):
            dr.jfr_inicia()
        self.assertEqual(chamadas, ["JFR.start"])

    def test_jfr_que_nao_esta_gravando_vira_alerta(self):
        dr = novo_driver()
        with mock.patch.object(P8, "jcmd", return_value=(0, "No available recordings.\n")), mock.patch.object(dr, "pid", return_value=123):
            dr.jfr_inicia()
        self.assertEqual(len(dr.est["alertas"]), 1)

    def test_religar_guarda_o_jfr_da_jvm_anterior(self):
        dr = novo_driver()
        open(dr.saida + "/jfr/p8-final.jfr", "w").write("antigo")
        with mock.patch.object(P8.r, "ligar", return_value="sha") as lig, mock.patch.object(dr, "pid", return_value=1), mock.patch.object(dr, "salvar"):
            dr.ligar("teste")
        self.assertFalse(os.path.exists(dr.saida + "/jfr/p8-final.jfr"))
        self.assertEqual(len([f for f in os.listdir(dr.saida + "/jfr") if f.startswith("p8-anterior-")]), 1)
        self.assertTrue(any("FlightRecording" in p for p in lig.call_args[0][2]))


class TesteDriverDaCarga(unittest.TestCase):
    def driver(self, carga=True):
        return novo_driver(carga)

    def test_planejar_escreve_o_plano_e_zera_a_marca_antiga(self):
        dr = self.driver()
        dr.est["carga"] = dict(montada=True, feitas=["CargaA", "CargaB"])        # marca de um mundo anterior
        dr.planejar_carga()
        c = dr.est["carga"]
        self.assertFalse(c["montada"])
        self.assertEqual(c["feitas"], [])
        self.assertEqual([b["nome"] for b in c["bases"]], ["CargaA", "CargaB"])
        self.assertEqual(c["esperado_itens"], {"15:0": 4608, "263:0": 768, "4:0": 1024})
        self.assertTrue(os.path.isfile(dr.saida + "/carga-plano.json"))
        self.assertNotIn("comandos", json.load(open(dr.saida + "/carga-plano.json"))["bases"][0])
        self.assertEqual(json.load(open(dr.estado_path))["carga"]["bases"][0]["nome"], "CargaA")        # persistido
        self.assertTrue(any("ids dos canos" in a for a in dr.est["alertas"]))      # a base de teste nao tem level.dat: padrao, com alerta

    def test_sem_carga_nao_planeja_nada(self):
        dr = self.driver(carga=False)
        dr.est["carga"] = dict(montada=True)
        dr.planejar_carga()
        self.assertIsNone(dr.est["carga"])

    def test_nao_ha_lugar_sai_com_falha(self):
        dr = self.driver()
        with mock.patch.object(P8, "distancia_em_secoes", lambda caixa, ponto, folga_blocos=128: 0):
            with self.assertRaises(SystemExit) as e:
                dr.planejar_carga()
        self.assertEqual(e.exception.code, 2)
        self.assertTrue(any("carga sintetica" in f for f in dr.est["falhas"]))

    def montar_com_console_falso(self, dr, chunk_ok=True, respostas=None):
        enviados = []

        def cmd(copia, texto):
            enviados.extend(texto.split("\n"))
        n_cmds = sum(b["n_comandos"] for b in dr.est["carga"]["bases"])
        with mock.patch.object(P8.r, "cmd", cmd), mock.patch.object(P8.r, "tamanho", return_value=0), mock.patch.object(P8.time, "sleep"), \
                mock.patch.object(P8.PF, "lido_desde", return_value="Block placed\n" * (n_cmds if respostas is None else respostas)), \
                mock.patch.object(dr, "chunk_pronto", return_value=chunk_ok):
            return dr.monta_carga(), enviados

    def test_monta_uma_vez_so(self):
        dr = self.driver()
        dr.planejar_carga()
        ncmds = [b["n_comandos"] for b in dr.est["carga"]["bases"]]
        ok, enviados = self.montar_com_console_falso(dr, respostas=max(ncmds))
        self.assertTrue(ok)
        self.assertEqual(len(enviados), sum(ncmds))
        self.assertTrue(dr.est["carga"]["montada"])
        self.assertEqual(dr.est["carga"]["feitas"], ["CargaA", "CargaB"])
        self.assertEqual(len([e for e in enviados if 'id:"' in e]), 0)
        ok2, enviados2 = self.montar_com_console_falso(dr)
        self.assertTrue(ok2)
        self.assertEqual(enviados2, [])                                            # com a marca, nao reenvia nada (reabasteceria os baus)

    def test_marca_montada_basta_mesmo_sem_a_lista_de_bases_feitas(self):
        dr = self.driver()
        dr.planejar_carga()
        dr.est["carga"]["montada"] = True                                          # a marca sozinha ja impede o reenvio (reabasteceria os baus)
        ok, enviados = self.montar_com_console_falso(dr)
        self.assertTrue(ok)
        self.assertEqual(enviados, [])

    def test_retoma_do_meio_sem_repetir_a_base_feita(self):
        dr = self.driver()
        dr.planejar_carga()
        dr.est["carga"]["feitas"] = ["CargaA"]                                     # uma base ja foi
        ncmds = dr.est["carga"]["bases"][1]["n_comandos"]
        ok, enviados = self.montar_com_console_falso(dr, respostas=ncmds)
        self.assertEqual(len(enviados), ncmds)
        self.assertTrue(all(int(e.split()[3]) > 0 for e in enviados))              # so os comandos da base B (z positivo); a A ja tinha sido feita
        self.assertEqual(dr.est["carga"]["feitas"], ["CargaA", "CargaB"])

    def test_chunk_que_nao_carregou_nao_monta_e_marca(self):
        dr = self.driver()
        dr.planejar_carga()
        ok, enviados = self.montar_com_console_falso(dr, chunk_ok=False)
        self.assertFalse(ok)
        self.assertEqual(enviados, [])
        self.assertEqual(dr.est["carga"]["montagem"]["nao_colocados_bases"], ["CargaA", "CargaB"])
        self.assertTrue(any("nao carregaram" in a for a in dr.est["alertas"]))

    def test_base_que_respondeu_pouco_e_marcada(self):
        dr = self.driver()
        dr.planejar_carga()
        ok, _ = self.montar_com_console_falso(dr, respostas=10)
        self.assertFalse(ok)
        self.assertEqual(dr.est["carga"]["montagem"]["nao_colocados_bases"], ["CargaA", "CargaB"])

    def test_grupos_dos_bots_da_carga(self):
        dr = self.driver()
        dr.planejar_carga()
        vistos = []
        with mock.patch.object(dr, "entra_e_posiciona", side_effect=lambda nome, g, tentativas=4: vistos.append((nome, g)) or True):
            self.assertTrue(dr.sobe_carga())
        self.assertEqual([n for n, _ in vistos], ["CargaA", "CargaB"])
        for nome, g in vistos:
            self.assertEqual((g["rota"], g["tam"], g["nomes"]), ("parado", 0, [nome]))
            self.assertIn("x", g)
            self.assertIn("z", g)
            self.assertEqual(dr.est["grupos"][nome], g)
        # a ordem de bot do 'entra_e_posiciona' com rota 'parado' usa x e z do grupo (nao procura em sites.bot_posicoes)
        self.assertEqual((vistos[0][1]["x"], vistos[0][1]["z"]), tuple(dr.est["carga"]["bases"][0]["bot"]))
        self.assertTrue(P8.CG.cabe_na_janela(dr.est["carga"]["bases"][0]["caixa"], (vistos[0][1]["x"], vistos[0][1]["z"])))

    def test_confere_bots_religa_o_bot_da_carga_no_lugar_dele(self):
        dr = self.driver()
        dr.planejar_carga()
        with mock.patch.object(dr, "entra_e_posiciona", return_value=True):
            dr.sobe_carga()
        antigo = "10:00:00 [CargaA] pos 1 2 3 chunks_recebidos 4\n"
        for g in dr.est["grupos"].values():
            open(g["log"], "w").write(antigo)
        chamadas = []
        with mock.patch.object(dr, "entra_e_posiciona", side_effect=lambda nome, g, tentativas=4: chamadas.append((nome, g.get("rota"), g["x"], g["z"])) or True), \
                mock.patch.object(P8, "bot_caiu", side_effect=lambda txt, nome, *a, **k: nome == "CargaA"):
            dr.confere_bots()
        self.assertEqual(chamadas, [("CargaA", "parado", dr.est["carga"]["bases"][0]["bot"][0], dr.est["carga"]["bases"][0]["bot"][1])])


class TesteRegistroDoInicio(unittest.TestCase):
    def test_inicio_com_e_sem_carga_escreve_arquivos_certos(self):
        dr = novo_driver()
        txt = "ultimo tick: regioes elegiveis 4 de 8 com tile; tiles no contexto da fase 132 de 512 validos\nparalelo, ultimo tick: lotes 4 com 132 tile(s); somados: 1 lotes, 2 tiles, em 3 ticks com lotes\n"
        d = dict(elegiveis=4, com_tile=8, tiles_fase=132, lotes=4, tiles_lote=132, modo="paralelo")
        with mock.patch.object(P8.L, "esperar_lotes", return_value=(True, d)) as el, mock.patch.object(dr, "estado_jogo", return_value=(txt, d)), \
                mock.patch.object(P8.PF, "ler_regioes", return_value=([], None, ["x"])), mock.patch.object(P8.PF, "resposta", return_value=["m"]):
            ini, dd, regs, mot = dr.registra_inicio("-antes-da-carga")
        self.assertEqual(el.call_args[0][1], 4)                                    # espera 4 lotes antes de ler (lotes e do ultimo tick)
        self.assertTrue(os.path.isfile(dr.saida + "/inicio-antes-da-carga-estado.txt"))
        self.assertEqual((ini["elegiveis"], ini["lotes"], ini["tiles_lote"]), (4, 4, 132))


class TesteOrdemDoPreparo(unittest.TestCase):
    """preparar_e_subir inteiro com o servidor, os bots e os comandos trocados por registros: a ORDEM (carga depois do registro de antes e antes
    dos andarilhos), o que vai para o estado e o criterio do conjunto elegivel."""

    def roda(self, d_depois, carga=True):
        dr = novo_driver(carga)
        ordem = []
        base = dict(elegiveis=4, com_tile=8, tiles_fase=132, lotes=4, tiles_lote=132, modo="paralelo")
        regs0 = [dict(id=1, x0=1280, x1=1791, z0=0, z1=511, chunks=257, tiles=296)]
        regs1 = regs0 + [dict(id=9, x0=-1536, x1=-1281, z0=-1536, z1=-1281, chunks=81, tiles=420),
                         dict(id=10, x0=-1536, x1=-1281, z0=1536, z1=1791, chunks=81, tiles=420)]
        leituras = iter([(dict(base), dict(base), regs0, ["m"]), (dict(d_depois), dict(d_depois), regs1, ["m"])] if carga else [(dict(d_depois), dict(d_depois), regs0, ["m"])])

        def registra(sufixo=""):
            ordem.append("registra" + sufixo)
            return next(leituras)
        with mock.patch.object(dr, "criar_copia_se_preciso"), mock.patch.object(P8.r, "algum_servidor", return_value=False), \
                mock.patch.object(P8.L, "preparar_copia", side_effect=lambda *a, **k: ordem.append("restaura")), \
                mock.patch.object(dr, "ligar", side_effect=lambda *a, **k: ordem.append("liga")), mock.patch.object(P8.L, "conferir_visao_arquivo", return_value=True), \
                mock.patch.object(dr, "sobe_sitios", side_effect=lambda t: ordem.append("bots-sitios") or (True, True)), \
                mock.patch.object(P8.L, "conferir_visao_jogo", return_value=True), mock.patch.object(dr, "registra_inicio", side_effect=registra), \
                mock.patch.object(dr, "sobe_carga", side_effect=lambda: ordem.append("bots-carga") or True), \
                mock.patch.object(dr, "monta_carga", side_effect=lambda: ordem.append("monta-carga") or True), mock.patch.object(dr, "pausa"), \
                mock.patch.object(dr, "sobe_andarilhos", side_effect=lambda: ordem.append("andarilhos") or True), \
                mock.patch.object(dr, "jfr_inicia", side_effect=lambda: ordem.append("jfr")), mock.patch.object(P8.time, "sleep"):
            dr.preparar_e_subir()
        return dr, ordem

    def test_ordem_e_conjunto_certo(self):
        dr, ordem = self.roda(dict(elegiveis=4, com_tile=10, tiles_fase=132, lotes=4, tiles_lote=132, modo="paralelo"))
        self.assertEqual(ordem, ["restaura", "liga", "bots-sitios", "registra-antes-da-carga", "bots-carga", "monta-carga", "registra", "andarilhos", "jfr"])
        self.assertTrue(dr.est["conjunto_elegivel"]["ok"])
        self.assertEqual(dr.est["falhas"], [])
        self.assertEqual(dr.est["fase"], "rodando")
        self.assertEqual(dr.est["inicio"]["com_tile"], 10)                          # o registro de referencia e o DEPOIS da carga
        self.assertEqual(dr.est["inicio_antes_da_carga"]["com_tile"], 8)
        rg = dr.est["carga"]["regioes"]
        self.assertEqual((rg["regioes_novas"], rg["alertas"]), (2, []))
        self.assertTrue(dr.est["carga"]["bots_ok"])

    def test_conjunto_diferente_vira_alerta_e_falha_mas_o_teste_segue(self):
        dr, ordem = self.roda(dict(elegiveis=5, com_tile=10, tiles_fase=156, lotes=5, tiles_lote=156, modo="paralelo"))
        self.assertFalse(dr.est["conjunto_elegivel"]["ok"])
        self.assertTrue(any("conjunto elegivel" in f for f in dr.est["falhas"]))
        self.assertTrue(any("conjunto elegivel" in a for a in dr.est["alertas"]))
        self.assertEqual(dr.est["fase"], "rodando")

    def test_sem_carga_so_um_registro_e_o_mesmo_criterio(self):
        dr, ordem = self.roda(dict(elegiveis=4, com_tile=8, tiles_fase=132, lotes=4, tiles_lote=132, modo="paralelo"), carga=False)
        self.assertEqual(ordem, ["restaura", "liga", "bots-sitios", "registra", "andarilhos", "jfr"])
        self.assertIsNone(dr.est["carga"])
        self.assertTrue(dr.est["conjunto_elegivel"]["ok"])
        self.assertNotIn("inicio_antes_da_carga", dr.est)


class TesteResumo(unittest.TestCase):
    def saida(self, carga_ok=True, conj_ok=True, ligada=True):
        d = tempfile.mkdtemp(prefix="p8res-")
        os.makedirs(d + "/fotos")
        P = dict(modo="paralelo", threads=3, duracao_s=3600, religar=False, carga=dict(ligada=ligada, bases=2, kits=2))
        carga = dict(bases=[dict(nome="CargaA")], esperado_itens={"15:0": 100, "263:0": 50, "4:0": 256}, regioes=dict(
            regioes_novas=1, com_tile_antes=8, com_tile_depois=9, alertas=[], por_base=[dict(nome="CargaA", regiao=9, serie=True)]))
        est = dict(params=P, fase="fim", jar_sha="x", motivo_fim="tempo cumprido", falhas=[], alertas=[], acum={}, jvm_saiu_apos_stop=True,
                   conjunto_elegivel=CG.conferir_conjunto(dict(elegiveis=4 if conj_ok else 3, lotes=4, tiles_lote=132), "paralelo"),
                   carga=carga if ligada else None, inicio=dict(elegiveis=4, com_tile=9, lotes=4, tiles_lote=132))
        if not conj_ok:
            est["falhas"].append("criterio 'conjunto elegivel': x")
        json.dump(est, open(d + "/estado.json", "w"))
        mem = dict(vivos_bytes=2 ** 30, threads_jvm=100, fds=50)
        disco = dict(console_log=1, mundo=1, logs_copia=1, jfr=1, saida=1, livre_gib=10)
        serie = [dict(rotulo="t0", decorrido_s=0, memoria=mem, disco=disco, estado=dict(elegiveis=4, lotes=4, tiles_lote=132), fotos_invariantes=dict(descontadas=0)),
                 dict(rotulo="final", decorrido_s=3600, memoria=mem, disco=disco, estado=dict(elegiveis=4, lotes=4, tiles_lote=132), fotos_invariantes=dict(descontadas=0))]
        open(d + "/series.jsonl", "w").write("\n".join(json.dumps(x) for x in serie) + "\n")

        def foto(rot, ore, ing, carv):
            f = dict(rot=rot, livro=1.0, sitios_tiles=5, sitios_chao=0, ctl_mapa={}, ctl_energia=0.0)
            if ligada:
                f.update(carga_mapa={"15:0": ore, "265:0": ing, "263:0": carv, "4:0": 256}, carga_energia=2e6, carga_energia_lidos=2, carga_energia_pontos=2,
                         carga_tiles=400, carga_chao=0)
            return f
        fs = [foto("t0", 100, 0, 50), foto("final", 0, 100 if carga_ok else 99, 45)]
        open(d + "/fotos/fotos.jsonl", "w").write("\n".join(json.dumps(x) for x in fs) + "\n")
        return d

    def linhas(self, **k):
        txt = P8.resumir(self.saida(**k))
        ls = txt.splitlines()
        return (lambda nome: next((l for l in ls if l.startswith(nome + " ")), None)), txt

    def test_tudo_certo(self):
        ls, txt = self.linhas()
        self.assertIn("PASSOU", ls("conjunto elegivel"))
        self.assertIn("PASSOU", ls("carga montada como planejado"))
        self.assertIn("PASSOU", ls("carga em serie: itens"))
        self.assertIn("PASSOU", ls("carga em serie: energia (cubos isolados)"))
        self.assertIn("INFORMATIVO", ls("regioes novas da carga em serie"))
        self.assertIn("TUDO PASSOU", txt)

    def test_conjunto_diferente_falha_o_criterio(self):
        ls, txt = self.linhas(conj_ok=False)
        self.assertIn("FALHOU", ls("conjunto elegivel"))
        self.assertIn("HA ITEM QUE FALHOU", txt)

    def test_perda_na_carga_falha(self):
        ls, txt = self.linhas(carga_ok=False)
        self.assertIn("FALHOU", ls("carga em serie: itens"))
        self.assertIn("HA ITEM QUE FALHOU", txt)

    def test_sem_carga_diz_que_esta_desligada(self):
        ls, txt = self.linhas(ligada=False)
        self.assertIn("INFORMATIVO", ls("carga sintetica"))
        self.assertIn("desligada", ls("carga sintetica"))
        self.assertIsNone(ls("carga em serie: itens"))
        self.assertIn("TUDO PASSOU", txt)

    def test_estado_antigo_sem_a_chave_nao_quebra(self):
        d = self.saida(ligada=False)
        est = json.load(open(d + "/estado.json"))
        del est["params"]["carga"], est["conjunto_elegivel"]
        est["carga"] = None
        json.dump(est, open(d + "/estado.json", "w"))
        txt = P8.resumir(d)
        self.assertIn("conjunto elegivel", txt)
        self.assertIn("INFORMATIVO", [l for l in txt.splitlines() if l.startswith("conjunto elegivel")][0])


class TesteFotosComContagemExtra(unittest.TestCase):
    def test_extra_entra_na_linha_da_foto_antes_de_apagar_o_region(self):
        PF = P8.PF
        d = tempfile.mkdtemp(prefix="p8foto-")
        mundo = d + "/copia/world-test"
        os.makedirs(mundo + "/region")
        open(mundo + "/level.dat", "wb").write(b"x")
        open(d + "/copia/console.log", "w").write("")
        vistos = []

        def extra(pasta):
            vistos.append(os.path.isdir(pasta + "/region"))
            return dict(carga_itens=7)
        f = PF.Fotos(d + "/copia", d + "/fotos", "t", espera_save=0, extra=extra, mundo=mundo)
        base = dict(ctl_itens=0, ctl_tipos=0, ctl_energia=0.0, ctl_tiles=0, ctl_chao=0, ctl_chunks=0, ctl_mapa={}, sitios_tiles=0, sitios_tiles_por_sitio={},
                    sitios_chao=0, sitios_tipos={})
        with mock.patch.object(PF, "contar_mundo", return_value=dict(base)), mock.patch.object(PF.r, "cmd"), mock.patch.object(PF.time, "sleep"), \
                mock.patch.object(PF, "livro_caixa", return_value=1.0):
            res = f.tirar("t0", manter=False)
        self.assertEqual(res["carga_itens"], 7)
        self.assertEqual(vistos, [True])
        self.assertFalse(os.path.isdir(d + "/fotos/t0/region"))                      # e depois apagou
        self.assertIn('"carga_itens": 7', open(d + "/fotos/fotos.jsonl").read())

    def test_sem_extra_nada_muda_e_extra_que_quebra_nao_derruba_a_foto(self):
        PF = P8.PF
        d = tempfile.mkdtemp(prefix="p8foto-")
        mundo = d + "/copia/world-test"
        os.makedirs(mundo + "/region")
        open(mundo + "/level.dat", "wb").write(b"x")
        open(d + "/copia/console.log", "w").write("")
        base = dict(ctl_itens=0, ctl_tipos=0, ctl_energia=0.0, ctl_tiles=0, ctl_chao=0, ctl_chunks=0, ctl_mapa={}, sitios_tiles=0, sitios_tiles_por_sitio={},
                    sitios_chao=0, sitios_tipos={})

        def roda(extra):
            f = PF.Fotos(d + "/copia", d + "/fotos", "t", espera_save=0, extra=extra, mundo=mundo)
            with mock.patch.object(PF, "contar_mundo", return_value=dict(base)), mock.patch.object(PF.r, "cmd"), mock.patch.object(PF.time, "sleep"), \
                    mock.patch.object(PF, "livro_caixa", return_value=1.0):
                return f.tirar("a", manter=False)
        self.assertNotIn("carga_itens", roda(None))
        res = roda(lambda pasta: 1 / 0)
        self.assertIn("extra_erro", res)


if __name__ == "__main__":
    unittest.main(verbosity=2)
