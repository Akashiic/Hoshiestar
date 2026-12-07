#!/usr/bin/env python3
"""Hoshiestar - Degrau C, passo 2: testes das ferramentas offline (NBT com tipo, escrita de regiao, montagem, corrupcao,
contagem de entidade e UUID, comparacao 'zero'). Monta mundos pequenos em pasta temporaria; nao usa servidor.

Rodar:  python3 servidor/src/test/porta/ferramentas/teste_ferramentas_porta.py
"""
import hashlib
import io
import json
import os
import shutil
import sys
import tempfile
import unittest
import zlib
from unittest import mock

AQUI = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, AQUI)
import porta_comum  # noqa: E402,F401
import nbt_tipado as T  # noqa: E402
import regiao_escrita as R  # noqa: E402
import mundo_nbt as N  # noqa: E402
import mundo_entidades as E  # noqa: E402
import mundo_contar as C  # noqa: E402
import mundo_comparar as CMP  # noqa: E402
import montar_mundo as M  # noqa: E402
import corromper_chunk as K  # noqa: E402
import limpar_vivos as LV  # noqa: E402
sys.path.insert(0, os.path.join(AQUI, "..", "..", "paralelo", "ferramentas"))
import b_roteiro_paralelo as ROT  # noqa: E402


def ler_bin(p):
    with open(p, "rb") as f:
        return f.read()


def gravar_txt(p, t):
    with open(p, "w") as f:
        f.write(t)


def sha_arq(p):
    return hashlib.sha256(ler_bin(p)).hexdigest()


def nova_copia(base=None):
    d = tempfile.mkdtemp(prefix="porta2-")
    gravar_txt(d + "/HOSHIESTAR-TEST-ENV.txt", "copia de teste\n")
    os.makedirs(d + "/world/region")
    return d, d + "/world"


class TesteNbtTipado(unittest.TestCase):
    def fixture(self):
        return T.CMP({
            "b": T.B(-5), "s": T.S(-300), "i": T.I(-70000), "l": T.L(-2 ** 40), "f": T.F(1.5), "d": T.D(-2.25),
            "ba": T.BA(b"\x00\x01\xff"), "ba0": T.BA(b""), "str": T.STR("ola ç"), "ia": T.IA([1, -2, 3]), "ia0": T.IA([]),
            "lista_d": T.LST(6, [1.0, 2.0]), "lista_vazia": T.LST(0, []), "lista_cmp": T.LST(10, [{"a": T.B(1)}, {}]),
            "lista_lista": T.LST(9, [(3, [1, 2]), (1, [])]), "sub": T.CMP({"x": T.CMP({})}),
        })

    def test_ida_e_volta_byte_a_byte(self):
        a = T.escrever(self.fixture(), "raiz")
        nome, tag = T.ler(a)
        self.assertEqual(nome, "raiz")
        self.assertEqual(T.escrever(tag, nome), a)
        self.assertEqual(tag.valor["b"], T.B(-5))              # o tipo e guardado (o ler_nbt de mundo_nbt perderia)
        self.assertEqual(tag.valor["ia"].tipo, 11)
        self.assertEqual(tag.valor["lista_d"].valor, (6, [1.0, 2.0]))

    def test_o_leitor_antigo_le_o_que_escrevemos(self):
        d = N.ler_nbt(T.escrever(self.fixture(), ""))
        self.assertEqual((d["b"], d["s"], d["i"], d["l"], d["str"], d["ia"]), (-5, -300, -70000, -2 ** 40, "ola ç", [1, -2, 3]))

    def test_truncado_levanta(self):
        a = T.escrever(self.fixture(), "")
        with self.assertRaises(Exception):
            T.ler(a[:-7])


class TesteRegiaoEscrita(unittest.TestCase):
    def test_recusa_fora_de_copia_e_servidor_ligado(self):
        d = tempfile.mkdtemp(prefix="porta2-")
        os.makedirs(d + "/world/region")
        with self.assertRaises(SystemExit) as c:
            R.exigir_copia_parada(d + "/world")
        self.assertIn("nao esta numa copia de teste", str(c.exception))
        gravar_txt(d + "/HOSHIESTAR-TEST-ENV.txt", "x")
        self.assertEqual(R.exigir_copia_parada(d + "/world"), os.path.realpath(d))
        with mock.patch.object(R, "servidor_vivo_em", return_value=True), self.assertRaises(SystemExit) as c:
            R.exigir_copia_parada(d + "/world")
        self.assertIn("ligado", str(c.exception))

    def test_gravar_cabe_no_lugar_ou_vai_para_o_fim_sem_mexer_nos_outros(self):
        d, w = nova_copia()
        M.montar(w, 0, 0, 0, "a", 1, 0, 0)
        M.montar(w, 0, 1, 0, "b", 1, 0, 0)
        reg = R.caminho_regiao(w, 0, 0, 0)
        antes_b = R.setores_do_chunk(reg, 1, 0)
        # chunk 0,0 cresce de 1 setor para varios: vai para o fim; o 1,0 nao muda
        M.montar(w, 0, 0, 0, "grande", 300, 0, 0)
        self.assertEqual(R.setores_do_chunk(reg, 1, 0), antes_b)
        self.assertGreater(len(R.ler_chunk(w, 0, 0, 0).valor["Level"].valor["Entities"].valor[1]), 300)
        self.assertEqual(len(ler_bin(reg)) % 4096, 0)


class TesteMontagem(unittest.TestCase):
    def test_montagem_marcada_e_lida_pelas_ferramentas_antigas(self):
        d, w = nova_copia()
        man = M.montar(w, 0, 2, -3, "teste", 3, 2, 1)
        self.assertEqual([e["nome"] for e in man["entidades"]], ["teste-ent-001", "teste-ent-002", "teste-ent-003"])
        self.assertEqual(len(set(e["uuid"] for e in man["entidades"])), 3)
        self.assertEqual(man["itens_bau"], ["teste-item-001", "teste-item-002"])
        # o leitor sem tipo (mundo_nbt) acha o chunk, as posicoes e os itens
        chunks = list(N.todos_os_chunks(w, 0))
        self.assertEqual([(c[0], c[1]) for c in chunks], [(2, -3)])
        itens, _, tiles, chao, _ = C.contar(w, None, 0)
        self.assertEqual((tiles, chao), (1, 1))
        self.assertEqual(itens, {"280:0": 3})             # 2 no bau + 1 no chao
        res = E.contar(w)
        d0 = res["dims"][0]
        self.assertEqual((d0["tipos"], d0["marcadas"]), ({"Pig": 3, "Item": 1}, {"teste-ent-001": 1, "teste-ent-002": 1, "teste-ent-003": 1}))
        self.assertEqual(d0["marcadores"], {"teste-item-001": 1, "teste-item-002": 1, "teste-chao-001": 1})
        self.assertEqual([u for u, v in res["uuids"].items() if len(v) > 1], [])

    def test_chunk_existente_so_recebe_acrescimo(self):
        d, w = nova_copia()
        M.montar(w, 0, 0, 0, "um", 2, 0, 0)
        raiz1 = R.ler_chunk(w, 0, 0, 0)
        M.montar(w, 0, 0, 0, "dois", 1, 1, 0)
        raiz2 = R.ler_chunk(w, 0, 0, 0)
        e1 = raiz1.valor["Level"].valor["Entities"].valor[1]
        e2 = raiz2.valor["Level"].valor["Entities"].valor[1]
        self.assertEqual(e2[:len(e1)], e1)
        self.assertEqual(len(e2), 3)
        self.assertEqual(raiz2.valor["Level"].valor["Biomes"], raiz1.valor["Level"].valor["Biomes"])

    def test_recusa_mundo_que_nao_e_copia(self):
        d = tempfile.mkdtemp(prefix="porta2-")
        os.makedirs(d + "/region")
        with self.assertRaises(SystemExit):
            M.montar(d, 0, 0, 0)
        self.assertEqual(os.listdir(d + "/region"), [])


class TesteContagem(unittest.TestCase):
    def mundo(self):
        d, w = nova_copia()
        M.montar(w, 0, 0, 0, "a", 2, 1, 0)
        # montaria aninhada (Riding), UUID repetido entre dois chunks e uma entidade guardada dentro de uma tile
        raiz = R.ler_chunk(w, 0, 0, 0)
        lv = raiz.valor["Level"].valor
        dono = M.entidade_marcada("a-dono", 1.5, 64, 1.5)
        dono["Riding"] = T.CMP(M.entidade_marcada("a-cavalo", 1.5, 64, 1.5, tipo="Horse"))
        lv["Entities"].valor[1].append(dono)
        lv["TileEntities"].valor[1].append({"id": T.STR("MobSpawner"), "x": T.I(3), "y": T.I(64), "z": T.I(3),
                                            "Dentro": T.CMP(M.entidade_marcada("a-na-tile", 3, 64, 3, tipo="Zombie"))})
        R.gravar_chunk(w, 0, 0, 0, raiz)
        M.montar(w, 0, 1, 0, "b", 1, 0, 0)
        raiz = R.ler_chunk(w, 0, 1, 0)
        raiz.valor["Level"].valor["Entities"].valor[1].append(M.entidade_marcada("a-ent-001", 20, 64, 2))     # mesmo UUID do 'a-ent-001'
        R.gravar_chunk(w, 0, 1, 0, raiz)
        # outra dimensao
        os.makedirs(w + "/DIM-1/region")
        M.montar(w, -1, 0, 0, "n", 1, 0, 0)
        return w

    def test_contagem_por_tipo_uuid_repetido_e_estavel(self):
        w = self.mundo()
        res = E.contar(w)
        t0 = res["dims"][0]["tipos"]
        # porcos: a-ent-001, a-ent-002, a-dono, b-ent-001 e o a-ent-001 repetido = 5; cavalo: a-cavalo (Riding)
        self.assertEqual((t0["Pig"], t0["Horse"]), (5, 1))
        self.assertEqual(res["dims"][0]["tile_tipos"], {"MobSpawner/Zombie": 1})
        self.assertEqual(res["dims"][-1]["tipos"], {"Pig": 1})
        rep = {u: v for u, v in res["uuids"].items() if len(v) > 1}
        self.assertEqual(len(rep), 1)
        locais = list(rep.values())[0]
        self.assertEqual(sorted((l[0], l[1], l[2]) for l in locais), [(0, 0, 0), (0, 1, 0)])
        b1, b2 = io.StringIO(), io.StringIO()
        E.escrever(b1, E.contar(w))
        E.escrever(b2, E.contar(w))
        self.assertEqual(b1.getvalue(), b2.getvalue())
        self.assertIn("uuid-repetido", b1.getvalue())
        self.assertNotIn(w, b1.getvalue())

    def test_chunk_ilegivel_e_sem_level_aparecem(self):
        w = self.mundo()
        k = tempfile.mkdtemp(prefix="porta2g-")
        K.corromper(w, 0, 1, 0, "bytes_ruins", k)
        K.corromper(w, 0, 0, 0, "sem_level", k)
        res = E.contar(w)
        self.assertEqual(res["dims"][0]["ilegiveis"], [(1, 0)])
        self.assertEqual(res["dims"][0]["sem_level"], [(0, 0)])
        self.assertEqual(res["dims"][0]["chunks"], 0)

    def test_diferenca_de_duas_saidas(self):
        w = self.mundo()
        a = tempfile.mktemp(prefix="porta2-s")
        b = tempfile.mktemp(prefix="porta2-s")
        gravar_txt(a, E.texto(E.contar(w)))
        gravar_txt(b, E.texto(E.contar(w)))
        self.assertEqual(E.diferenca(a, b), 0)
        raiz = R.ler_chunk(w, 0, 0, 0)
        raiz.valor["Level"].valor["Entities"].valor[1].pop()
        R.gravar_chunk(w, 0, 0, 0, raiz)
        gravar_txt(b, E.texto(E.contar(w)))
        with mock.patch("sys.stdout", new=io.StringIO()):
            self.assertGreater(E.diferenca(a, b), 0)


class TesteCorromper(unittest.TestCase):
    def preparar(self):
        d, w = nova_copia()
        for n in range(3):
            M.montar(w, 0, n, 0, "c%d" % n, 2, 1, 1)
        return w, tempfile.mkdtemp(prefix="porta2g-")

    def test_tres_modos_guardam_original_e_restauram_byte_a_byte(self):
        for modo in K.MODOS:
            w, g = self.preparar()
            reg = R.caminho_regiao(w, 0, 1, 0)
            antes = sha_arq(reg)
            outros = [R.setores_do_chunk(reg, c, 0) for c in (0, 2)]
            orig_payload = R.payload_do_chunk(reg, 1, 0)[1]
            info = K.corromper(w, 0, 1, 0, modo, g)
            self.assertNotEqual(sha_arq(reg), antes)
            self.assertEqual([R.setores_do_chunk(reg, c, 0) for c in (0, 2)], outros)      # os outros chunks nao mudam um byte
            self.assertEqual(K.bytes_originais(g, 0, 1, 0, w), orig_payload)               # bytes originais guardados
            self.assertEqual(info["sha256_payload"], hashlib.sha256(orig_payload).hexdigest())
            comp, novo = R.payload_do_chunk(reg, 1, 0)
            self.assertEqual(hashlib.sha256(novo).hexdigest(), info["sha256_payload_depois"])
            if modo == "bytes_ruins":
                with self.assertRaises(Exception):
                    zlib.decompress(novo)
            else:
                nbt = T.ler(zlib.decompress(novo))[1].valor
                if modo == "sem_level":
                    self.assertNotIn("Level", nbt)
                else:
                    self.assertIn("Level", nbt)
                    self.assertNotIn("Sections", nbt["Level"].valor)
            with self.assertRaises(SystemExit):          # nao corrompe duas vezes sem restaurar (perderia o original)
                K.corromper(w, 0, 1, 0, modo, g)
            K.restaurar(w, 0, 1, 0, g)
            self.assertEqual(sha_arq(reg), antes, modo)

    def test_restaurar_com_arquivo_mudado_nao_perde_outro_chunk(self):
        """O servidor rodou entre corromper e restaurar: o chunk 2,0 foi regravado MAIOR (foi para o fim do arquivo). Nada pode sumir."""
        w, g = self.preparar()
        reg = R.caminho_regiao(w, 0, 0, 0)
        orig0 = R.payload_do_chunk(reg, 0, 0)[1]
        K.corromper(w, 0, 0, 0, "sem_level", g)
        raiz = R.ler_chunk(w, 0, 2, 0)
        lv = raiz.valor["Level"].valor
        lv["Entities"].valor[1].extend(M.entidade_marcada("novo-ent-%03d" % n, 3, 64, 3) for n in range(1, 400))
        lv["Entities"].valor[1][-1]["CustomName"] = T.STR("x" * 9000)                 # passa de um setor
        R.gravar_chunk(w, 0, 2, 0, raiz)
        depois2 = R.ler_chunk(w, 0, 2, 0)
        tam = os.path.getsize(reg)
        info = K.restaurar(w, 0, 0, 0, g)
        self.assertTrue(info["restauro"].startswith("so_o_chunk"), info["restauro"])
        self.assertGreaterEqual(os.path.getsize(reg), tam)                            # nao corta o arquivo
        self.assertEqual(R.ler_chunk(w, 0, 2, 0), depois2)                            # o chunk gravado pelo "servidor" esta inteiro
        self.assertEqual(R.payload_do_chunk(reg, 0, 0)[1], orig0)                     # e o corrompido voltou ao original
        self.assertIsNotNone(R.ler_chunk(w, 0, 1, 0))

    def test_montar_recusa_prefixo_repetido_e_base(self):
        d, w = nova_copia()
        M.montar(w, 0, 0, 0, "dup", 1, 1, 0)
        with self.assertRaises(SystemExit):
            M.montar(w, 0, 3, 0, "dup", 1, 1, 0)                                      # outro chunk, mesmo prefixo
        with self.assertRaises(SystemExit):
            M.montar(w, 0, 0, 0, "dup", 1, 1, 0)                                      # mesmo chunk, de novo
        with mock.patch.object(R, "raiz_da_copia", return_value="/srv/hoshie/base-68"), self.assertRaises(SystemExit):
            R.exigir_copia_parada("/srv/hoshie/base-68/world-test")

    def test_chunk_que_nao_existe_e_copia_ligada(self):
        w, g = self.preparar()
        with self.assertRaises(SystemExit):
            K.corromper(w, 0, 9, 9, "sem_level", g)
        with mock.patch.object(R, "servidor_vivo_em", return_value=True), self.assertRaises(SystemExit):
            K.corromper(w, 0, 1, 0, "sem_level", g)


class TesteComparaZero(unittest.TestCase):
    def dois(self):
        d1, w1 = nova_copia()
        M.montar(w1, 0, 0, 0, "z", 3, 2, 1)
        os.makedirs(w1 + "/DIM1/region")
        M.montar(w1, 1, 0, 0, "e", 1, 0, 0)
        d2 = tempfile.mkdtemp(prefix="porta2-")
        shutil.copytree(w1, d2 + "/world")
        gravar_txt(d2 + "/HOSHIESTAR-TEST-ENV.txt", "x")
        return w1, d2 + "/world"

    def roda(self, x, y):
        f = io.StringIO()
        return CMP.comparar_zero(x, y, f), f.getvalue()

    def test_iguais_dao_zero(self):
        x, y = self.dois()
        n, txt = self.roda(x, y)
        self.assertEqual(n, 0, txt)
        self.assertIn("TOTAL de diferencas: 0", txt)
        self.assertIn("dim 1 mundo", txt)                    # as duas dimensoes entram

    def test_diferenca_de_entidade_item_e_uuid_aparece(self):
        x, y = self.dois()
        raiz = R.ler_chunk(y, 0, 0, 0)
        lv = raiz.valor["Level"].valor
        lv["Entities"].valor[1].pop(0)                       # uma entidade a menos
        lv["TileEntities"].valor[1][0]["Items"].valor[1][0]["Count"] = T.B(5)      # item mudou no bau
        lv["Entities"].valor[1].append(M.entidade_marcada("z-ent-002", 1, 64, 1))  # UUID repetido
        R.gravar_chunk(y, 0, 0, 0, raiz)
        n, txt = self.roda(x, y)
        self.assertGreater(n, 0)
        self.assertIn("item 280:0", txt)
        self.assertIn("uuid-repetido", txt)
        self.assertIn("marcada", txt)


def arvore_de_mobs(w, dim=0, cx=0, cz=0, andar=0.0, ticks=0, ultimo=0):
    """Poe, no chunk, 3 mobs vivos sem nome de montagem e 1 com. Depois 'andar' muda a posicao deles (para o outro mundo)."""
    raiz = R.ler_chunk(w, dim, cx, cz)
    lv = raiz.valor["Level"].valor
    ents = lv["Entities"].valor[1]
    for n in range(3):
        e = M.entidade_marcada("x", cx * 16 + 3.5 + n, 64, cz * 16 + 3.5, dim, "Squid")
        e.pop("CustomName")
        e.pop("CustomNameVisible")
        e["UUIDMost"], e["UUIDLeast"] = T.L(1000 + n), T.L(2000 + n)
        e["Pos"] = T.LST(6, [cx * 16 + 3.5 + n + andar, 64.0, cz * 16 + 3.5])
        e["Spigot.ticksLived"] = T.I(ticks)
        ents.append(e)
    lv["LastUpdate"] = T.L(ultimo)
    R.gravar_chunk(w, dim, cx, cz, raiz)


class TesteComparaCompleto(unittest.TestCase):
    """Rodada 2: o comparador do modo zero nao corta linhas, casa entidade por UUID, mostra o LastUpdate e agrupa em classes."""

    def dois(self, andar=0.0, ticks_y=0, ultimo_y=500, n=30, chunk2_y=1000):
        """Dois mundos iguais com 3 chunks: (0,0) com a montagem e 3 squids (LastUpdate 500 em X e `ultimo_y` em Y), (1,0) e (2,0) com
        LastUpdate 1000 (o 'salvamento da parada'; em Y o (2,0) leva `chunk2_y`). `andar` e `ticks_y` mexem nos squids de Y."""
        d1, w1 = nova_copia()
        M.montar(w1, 0, 0, 0, "z", n, 1, 0)
        arvore_de_mobs(w1, ultimo=500)
        for cx in (1, 2):
            M.montar(w1, 0, cx, 0, "f%d" % cx, 0, 0, 0)
            raiz = R.ler_chunk(w1, 0, cx, 0)
            raiz.valor["Level"].valor["LastUpdate"] = T.L(1000)
            R.gravar_chunk(w1, 0, cx, 0, raiz)
        d2 = tempfile.mkdtemp(prefix="porta2-")
        shutil.copytree(w1, d2 + "/world")
        gravar_txt(d2 + "/HOSHIESTAR-TEST-ENV.txt", "x")
        w2 = d2 + "/world"
        raiz = R.ler_chunk(w2, 0, 0, 0)
        lv = raiz.valor["Level"].valor
        for e in lv["Entities"].valor[1]:
            if e["id"].valor == "Squid":
                e["Pos"] = T.LST(6, [e["Pos"].valor[1][0] + andar, 64.0, e["Pos"].valor[1][2]])
                e["Spigot.ticksLived"] = T.I(ticks_y)
        lv["LastUpdate"] = T.L(ultimo_y)
        R.gravar_chunk(w2, 0, 0, 0, raiz)
        raiz = R.ler_chunk(w2, 0, 2, 0)
        raiz.valor["Level"].valor["LastUpdate"] = T.L(chunk2_y)
        R.gravar_chunk(w2, 0, 2, 0, raiz)
        return w1, w2

    def roda(self, x, y):
        f = io.StringIO()
        return CMP.comparar_zero(x, y, f), f.getvalue()

    def test_mob_que_andou_e_um_objeto_com_campo_de_posicao_e_nao_duas_linhas_so_em(self):
        x, y = self.dois(andar=2.0)
        n, txt = self.roda(x, y)
        self.assertGreater(n, 0)
        self.assertNotIn("<so-em-X>", txt)
        self.assertNotIn("<so-em-Y>", txt)
        self.assertEqual(txt.count("/Pos[0]"), 3)             # 3 squids, uma linha cada
        self.assertIn("objetos distintos 3", txt)
        self.assertIn("[movimento]", txt)

    def test_sem_limite_de_linhas_todas_as_diferencas_aparecem(self):
        x, y = self.dois(andar=1.0, n=1)
        # 60 entidades andando: bem mais que os cortes antigos de 20 e 40 linhas
        for lado in (x, y):
            raiz = R.ler_chunk(lado, 0, 0, 0)
            lv = raiz.valor["Level"].valor
            for k in range(60):
                e = M.entidade_marcada("p-%03d" % k, 5.5, 64, 5.5, 0, "Squid")
                e.pop("CustomName")
                e["UUIDMost"], e["UUIDLeast"] = T.L(5000 + k), T.L(6000 + k)
                if lado == y:
                    e["Pos"] = T.LST(6, [9.5, 64.0, 5.5])
                lv["Entities"].valor[1].append(e)
            R.gravar_chunk(lado, 0, 0, 0, raiz)
        n, txt = self.roda(x, y)
        self.assertEqual(txt.count("[movimento]"), 63)        # 3 + 60: nenhuma cortada
        self.assertGreater(n, 60)
        self.assertIn("TOTAL de diferencas: %d" % n, txt)

    def test_chunk_descarregado_em_hora_diferente_e_marcado(self):
        x, y = self.dois(ticks_y=238, ultimo_y=738, chunk2_y=300)
        n, txt = self.roda(x, y)
        self.assertIn("chunks com LastUpdate diferente: 2 de 3 em comum (descarga em hora diferente: 1; salvo no fim so de um lado: 1; "
                      "salvo no fim nos dois lados: 0)", txt)
        self.assertIn("chunk (0,0) LastUpdate X=500 Y=738 [descarga em hora diferente]", txt)       # nenhum dos dois e o salvamento da parada (1000)
        self.assertIn("chunk (2,0) LastUpdate X=1000 Y=300 [salvo no fim so de um lado]", txt)       # X foi salvo na parada; Y saiu antes
        self.assertEqual(txt.count("[descarga-em-hora-diferente]"), 3)                              # ticksLived 0 x 238 = LastUpdate 500 x 738

    def test_ticks_com_diferenca_de_outro_tamanho_nao_ganha_o_rotulo_de_descarga(self):
        x, y = self.dois(ticks_y=5, ultimo_y=738)
        n, txt = self.roda(x, y)
        self.assertEqual(txt.count("[descarga-em-hora-diferente]"), 0)                              # 5 != 238
        self.assertEqual(txt.count("ticksLived X=0 Y=5 [outro]"), 3)

    def test_classificar_hora(self):
        self.assertEqual(CMP.classificar_hora(500, 738, 1000, 1000), CMP.TAG_HORA)
        self.assertEqual(CMP.classificar_hora(1000, 300, 1000, 1000), CMP.TAG_FIM_UM)
        self.assertEqual(CMP.classificar_hora(300, 1000, 1000, 1000), CMP.TAG_FIM_UM)
        self.assertEqual(CMP.classificar_hora(1000, 1020, 1000, 1020), CMP.TAG_FIM_DOIS)

    def test_bloco_diferente_so_decodifica_a_secao_que_difere_e_leva_o_id(self):
        x, y = self.dois()
        raiz = R.ler_chunk(y, 0, 0, 0)
        lv = raiz.valor["Level"].valor
        M.por_bloco(lv, 3, 63, 3, 2)             # pedra -> id 2, numa secao que existe nos dois lados
        M.por_bloco(lv, 5, 200, 5, 4)            # secao que so existe em Y
        R.gravar_chunk(y, 0, 0, 0, raiz)
        out, resumo = CMP.comparar_mundos(x, y, (1, 1, 0, 0), 0)
        bl = [o for o in out if o[0] == "blocos"]
        self.assertEqual(bl, [("blocos", (3, 63, 3), "id,meta", (1, 0), (2, 0)), ("blocos", (5, 200, 5), "<so-em-Y>", "", "")])
        self.assertEqual(resumo["blocos"][1] - resumo["blocos"][0], 1)          # um bloco nao-ar a mais em Y (o de y=200; o outro so trocou de id)
        cl = CMP.classes_de(CMP.coletar_zero(x, y))
        self.assertEqual(cl[(0, "blocos", "bloco-2", "id,meta")], 1)
        self.assertEqual(cl[(0, "blocos", "bloco-4", "<so-num-lado>")], 1)
        # (a simetria completa, sem bloco de id trocado, esta em test_classes_sao_simetricas_com_objeto_so_de_um_lado)

    def test_iguais_continuam_dando_zero(self):
        x, y = self.dois()
        n, txt = self.roda(x, y)
        self.assertEqual(n, 0, txt)
        self.assertIn("chunks com LastUpdate diferente: 0 de 3 em comum", txt)

    def test_modo_mca_antigo_continua_com_a_chave_por_posicao(self):
        x, y = self.dois(andar=2.0)
        out, _ = CMP.comparar_mundos(x, y, (1, 1, 0, 0), 0)
        self.assertTrue(any(o[2] == "<so-em-X>" for o in out))      # como no Degrau B: andou = some de um lado e aparece do outro
        out, _ = CMP.comparar_mundos(x, y, (1, 1, 0, 0), 0, "uuid")
        self.assertFalse(any(o[2].startswith("<so-em") for o in out))

    def test_classes_agrupam_campo_sem_indice_e_a_referencia_reprova_classe_nova(self):
        x, y = self.dois(andar=2.0)
        cl = CMP.classes_de(CMP.coletar_zero(x, y))
        self.assertEqual(cl[(0, "entidades", "Squid", "/Pos[]")], 3)
        self.assertEqual(CMP.campo_sem_indice("/side_3/grow"), "/side_N/grow")
        self.assertEqual(CMP.campo_sem_indice("/Pos[2]"), "/Pos[]")
        f = io.StringIO()
        CMP.escrever_classes(cl, f)
        arq = tempfile.mktemp(prefix="porta2-cls")
        gravar_txt(arq, f.getvalue() + "lixo que nao e classe\n")
        self.assertEqual(CMP.ler_classes(arq), cl)                  # ida e volta (tabulacao; o id 'Apple Cow' tem espaco)
        novas, avisos = CMP.comparar_classes(cl, cl)
        self.assertEqual((novas, avisos), ([], []))
        # o par do "candidato" ganha uma classe que o par do "jar antigo" nao tem, e uma com mais que o dobro
        cand = dict(cl)
        cand[(0, "tiles", "MobSpawner", "/Delay")] = 1
        cand[(0, "entidades", "Squid", "/Pos[]")] = 7
        novas, avisos = CMP.comparar_classes(cand, cl)
        self.assertEqual(novas, [(0, "tiles", "MobSpawner", "/Delay")])
        self.assertEqual(avisos, [(0, "entidades", "Squid", "/Pos[]")])

    def test_classes_sao_simetricas_com_objeto_so_de_um_lado(self):
        """'classes A B --referencia R' e 'classes B A --referencia R' dao o mesmo resultado, com bloco, tile, entidade e chunk so de um lado."""
        import subprocess
        x, y = self.dois(andar=2.0)
        raiz = R.ler_chunk(y, 0, 0, 0)
        lv = raiz.valor["Level"].valor
        M.por_bloco(lv, 5, 200, 5, 4)            # bloco (secao nova) so em Y
        R.gravar_chunk(y, 0, 0, 0, raiz)
        M.montar(y, 0, 3, 0, "so-y", 0, 0, 0)    # chunk so em Y
        for a, b in ((x, y), (y, x)):
            ca = CMP.classes_de(CMP.coletar_zero(a, b))
            self.assertEqual(ca, CMP.classes_de(CMP.coletar_zero(x, y)))
            self.assertFalse(any(k[3] in ("<so-em-X>", "<so-em-Y>") for k in ca), ca)
            self.assertTrue(any(k[3] == "<so-num-lado>" for k in ca), ca)
        ref = tempfile.mktemp(prefix="porta2-ref")
        gravar_txt(ref, "")
        saidas = []
        for a, b in ((x, y), (y, x)):
            out = tempfile.mktemp(prefix="porta2-out")
            r = subprocess.run([sys.executable, "-I", os.path.join(porta_comum.TOOLS, "mundo_comparar.py"), "classes", a, b, "--saida", out,
                                "--referencia", ref], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
            saidas.append((r.returncode, [l for l in open(out).read().splitlines() if l.startswith(("classe", "NOVA", "classes do par"))]))
        self.assertEqual(saidas[0], saidas[1])
        self.assertEqual(saidas[0][0], 1)

    def test_cli_classes_sai_com_codigo_da_referencia(self):
        import subprocess
        x, y = self.dois(andar=2.0)
        ref = tempfile.mktemp(prefix="porta2-ref")
        r = subprocess.run([sys.executable, "-I", os.path.join(porta_comum.TOOLS, "mundo_comparar.py"), "classes", x, x, "--saida", ref],
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
        self.assertEqual(r.returncode, 0, r.stdout)                 # X x X: nenhuma classe
        self.assertEqual(CMP.ler_classes(ref), {})
        out = tempfile.mktemp(prefix="porta2-out")
        r = subprocess.run([sys.executable, "-I", os.path.join(porta_comum.TOOLS, "mundo_comparar.py"), "classes", x, y, "--saida", out,
                            "--referencia", ref], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
        self.assertEqual(r.returncode, 1, r.stdout)                 # classe do candidato que o jar antigo nao tem
        txt = open(out).read()
        self.assertIn("NOVA\t0\tentidades\tSquid\t/Pos[]", txt)
        r = subprocess.run([sys.executable, "-I", os.path.join(porta_comum.TOOLS, "mundo_comparar.py"), "classes", x, y, "--saida", out],
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
        self.assertEqual(r.returncode, 0, r.stdout)                 # sem --referencia so lista
        r = subprocess.run([sys.executable, "-I", os.path.join(porta_comum.TOOLS, "mundo_comparar.py"), "zero", x, y, "--saida", out],
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
        self.assertEqual(r.returncode, 1, r.stdout)
        self.assertIn("TOTAL de diferencas", open(out).read())


class TesteLimparVivos(unittest.TestCase):
    def mundo(self):
        d, w = nova_copia()
        M.montar(w, 0, 0, 0, "m", 2, 1, 1, 1)                  # 2 porcos marcados (vivos, nome de montagem), bau, item no chao, 1 moldura
        arvore_de_mobs(w)                                       # + 3 squids sem nome
        M.montar(w, 0, 1, 0, "n", 0, 1, 0)                     # outro chunk, sem vivo nenhum
        return w

    def test_tira_so_os_vivos_sem_nome_de_montagem(self):
        w = self.mundo()
        reg = R.caminho_regiao(w, 0, 1, 0)
        antes_outro = R.setores_do_chunk(reg, 1, 0)
        rel = LV.limpar(w, 0, ["m-"])
        self.assertEqual(rel["tirados"], {"Squid": 3})
        self.assertEqual(rel["mantidos"], {"Pig": 2})
        self.assertEqual(rel["chunks_mexidos"], 1)
        res = E.contar(w)
        d0 = res["dims"][0]
        self.assertEqual(d0["tipos"], {"Pig": 2, "Item": 1, "ItemFrame": 1})       # item no chao e moldura ficam
        self.assertEqual(d0["marcadas"], {"m-ent-001": 1, "m-ent-002": 1})
        self.assertEqual(R.setores_do_chunk(reg, 1, 0), antes_outro)               # o chunk sem vivo nao muda um byte
        self.assertEqual(LV.limpar(w, 0, ["m-"])["tirados"], {})                   # de novo: nada a tirar

    def test_simular_nao_grava_e_sem_prefixo_tira_ate_o_marcado(self):
        w = self.mundo()
        reg = R.caminho_regiao(w, 0, 0, 0)
        antes = sha_arq(reg)
        rel = LV.limpar(w, 0, [], simular=True)
        self.assertEqual(rel["tirados"], {"Pig": 2, "Squid": 3})
        self.assertTrue(rel["simulado"])
        self.assertEqual(sha_arq(reg), antes)

    def test_recusa_fora_de_copia_e_base(self):
        d = tempfile.mkdtemp(prefix="porta2-")
        os.makedirs(d + "/world/region")
        with self.assertRaises(SystemExit):
            LV.limpar(d + "/world", 0, [])
        with mock.patch.object(R, "raiz_da_copia", return_value="/srv/hoshie/base-68"), self.assertRaises(SystemExit):
            LV.limpar("/srv/hoshie/base-68/world-test", 0, [])


class TesteMolduraEMarcador(unittest.TestCase):
    def test_moldura_com_item_nomeado_e_contada_como_marcador_e_o_bloco_de_apoio_existe(self):
        d, w = nova_copia()
        man = M.montar(w, 0, 3, -2, "mo", 0, 0, 0, 2)
        self.assertEqual([m["nome"] for m in man["molduras"]], ["mo-moldura-001", "mo-moldura-002"])
        res = E.contar(w)
        self.assertEqual(res["dims"][0]["tipos"], {"ItemFrame": 2})
        self.assertEqual(res["dims"][0]["marcadores"], {"mo-moldura-001": 1, "mo-moldura-002": 1})
        self.assertEqual([u for u, v in res["uuids"].items() if len(v) > 1], [])
        lv = R.ler_chunk(w, 0, 3, -2).valor["Level"].valor
        for fr, m in zip(lv["Entities"].valor[1], man["molduras"]):
            px, py, pz = m["parede"]
            self.assertEqual((fr["TileX"].valor, fr["TileY"].valor, fr["TileZ"].valor), (px, py, pz))   # TileXYZ = o bloco da parede
            self.assertEqual(fr["Direction"].valor, 0)
            self.assertAlmostEqual(fr["Pos"].valor[1][2], pz + 1.0625)                                   # EntityHanging.setDirection, direcao 0
            sec = [sc for sc in lv["Sections"].valor[1] if sc["Y"].valor == py >> 4][0]
            self.assertEqual(sec["Blocks"].valor[((py & 15) << 8) | ((pz & 15) << 4) | (px & 15)], 1)    # pedra na parede
            self.assertEqual(px >> 4, 3)
            self.assertEqual(pz >> 4, -2)                                                                # parede e moldura no chunk
        with self.assertRaises(SystemExit):
            M.montar(w, 0, 4, -2, "mo", 0, 0, 0, 1)                                                      # prefixo repetido

    def test_altura_da_montagem_e_o_bloco_novo_zera_o_meta_e_o_add_de_antes(self):
        d, w = nova_copia()
        man = M.montar(w, 0, 0, 0, "alto", 1, 1, 1, 1, 100)
        self.assertEqual(man["bau"], [1, 100, 1])
        self.assertEqual(man["entidades"][0]["pos"][1], 100.0)
        self.assertEqual(man["molduras"][0]["parede"][1], 100)
        lv = R.ler_chunk(w, 0, 0, 0).valor["Level"].valor
        self.assertEqual([e["Pos"].valor[1][1] for e in lv["Entities"].valor[1] if e["id"].valor == "Item"], [100.5])
        # chunk que ja existia, com meta e Add sujos naquela posicao: o bloco novo nao herda
        i = (5 << 8) | (3 << 4) | 2                                   # x=2, y=5, z=3 na secao
        sec = {"Y": T.B(0), "Blocks": T.BA(bytes([7]) * 4096), "Data": T.BA(b"\xff" * 2048), "Add": T.BA(b"\xff" * 2048)}
        lv2 = {"Sections": T.LST(10, [sec])}
        M.por_bloco(lv2, 2, 5, 3, 54)
        s2 = lv2["Sections"].valor[1][0]
        self.assertEqual(s2["Blocks"].valor[i], 54)
        self.assertEqual(s2["Data"].valor[i >> 1] >> 4 if (i & 1) else s2["Data"].valor[i >> 1] & 15, 0)
        self.assertEqual(s2["Add"].valor[i >> 1] >> 4 if (i & 1) else s2["Add"].valor[i >> 1] & 15, 0)
        outro = (i + 1)                                               # o vizinho de nibble nao muda
        self.assertEqual(s2["Data"].valor[outro >> 1] >> 4 if (outro & 1) else s2["Data"].valor[outro >> 1] & 15, 15)

    def test_o_marcador_da_injecao_e_visto_offline_como_marcador_com_a_dimensao(self):
        """O que 'injetar marcar' grava (bau em x=cx*16+8, y=250 com um papel de nome 'hoshie-marca-<cx>-<cz>-<valor>') sai no
        mundo_entidades como 'marcador <dim> <nome> 1'. O nome vem de InjecaoMarca (Java); aqui se monta o NBT que o jogo grava."""
        d, w = nova_copia()
        os.makedirs(w + "/DIM7/region")
        cx, cz = -7, 14
        raiz = M.chunk_plano(cx, cz)
        lv = raiz.valor["Level"].valor
        lv["TileEntities"].valor[1].append(M.bau(cx * 16 + 8, 250, cz * 16 + 8, ["hoshie-marca-%d-%d-v1" % (cx, cz)]))
        R.gravar_chunk(w, 7, cx, cz, raiz)
        res = E.contar(w)
        self.assertEqual(res["dims"][7]["marcadores"], {"hoshie-marca--7-14-v1": 1})
        txt = E.texto(res)
        self.assertIn("marcador 7 hoshie-marca--7-14-v1 1", txt)
        a = tempfile.mktemp(prefix="porta2-s")
        b = tempfile.mktemp(prefix="porta2-s")
        gravar_txt(a, txt)
        lv["TileEntities"].valor[1][0]["Items"].valor[1][0]["tag"].valor["display"].valor["Name"] = T.STR("hoshie-marca--7-14-v2")
        R.gravar_chunk(w, 7, cx, cz, raiz)
        gravar_txt(b, E.texto(E.contar(w)))
        with mock.patch("sys.stdout", new=io.StringIO()) as out:
            self.assertEqual(E.diferenca(a, b), 2)             # v1 sumiu e v2 apareceu: o 'ler' offline separa o velho do novo
        self.assertIn("-v1", out.getvalue())
        self.assertIn("-v2", out.getvalue())


class TesteRoteiroGuardar(unittest.TestCase):
    def test_guardar_leva_o_console_log_junto_do_mundo(self):
        d = tempfile.mkdtemp(prefix="porta2-")
        os.makedirs(d + "/world-test/region")
        gravar_txt(d + "/world-test/level.dat", "x")
        gravar_txt(d + "/console.log", "linha do console\n")
        saida = d + "/saidas/A1"
        os.makedirs(d + "/saidas")
        ROT.guardar(d, saida)
        self.assertTrue(os.path.isfile(saida + "/level.dat"))
        self.assertEqual(open(saida + ".console.log").read(), "linha do console\n")
        os.remove(d + "/console.log")
        ROT.guardar(d, saida)                                   # sem console.log: so o mundo, sem erro
        self.assertEqual(open(saida + ".console.log").read(), "linha do console\n")

    def test_regras_sem_tick_aleatorio_so_quando_pedido(self):
        enviados = []
        with mock.patch.object(ROT, "cmd", side_effect=lambda c, t: enviados.append(t)), mock.patch.object(ROT.time, "sleep"):
            ROT.regras("/x")
            antes = list(enviados)
            ROT.regras("/x", True)
        self.assertNotIn("gamerule randomTickSpeed 0", antes)
        self.assertEqual(enviados[len(antes):], list(ROT.REGRAS_FIXAS) + ["gamerule randomTickSpeed 0"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
