#!/usr/bin/env python3
"""Teste isolado (sem servidor, sem mundo de verdade) do TESTE 8 EM BLOCOS (decisao 53): o modo bloco do p8_24h.py e o executor p9_blocos.py.

  python3 -I src/test/paralelo/ferramentas/p9_teste_blocos.py        (saida 0 = passou)

Cobre: a guarda do uptime (bloco cheio, encurtado, espera, estimativa errada); as transicoes do executor (limpo, cortado, com falha, retomada no
meio, JVM viva = erro sem kill, alvo cumprido); a comparacao de continuidade (bate; carvao cai passa; carvao sobe, minerio diferente e livro-caixa
diferente falham); que o modo bloco NUNCA restaura a base nem monta a carga (mock); que a retomada com o servidor morto em modo bloco nao religa;
o fim do bloco (snapshot, horas, sem religar); e o agregador com blocos de mentira. O que so um boot prova fica no relatorio."""
import json
import os
import sys
import tempfile
import unittest
from unittest import mock
import warnings

warnings.simplefilter("ignore")
tempfile.tempdir = os.path.join(os.environ.get("HOSHIE_SCRATCH", "/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad"), "tmp")
os.makedirs(tempfile.tempdir, exist_ok=True)
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
os.environ.setdefault("P7_SAIDA", tempfile.mkdtemp(prefix="p9teste-"))
import p8_24h as P8  # noqa: E402
import p9_blocos as B  # noqa: E402

H = 3600


def escrever(caminho, dados):
    os.makedirs(os.path.dirname(caminho), exist_ok=True)
    open(caminho, "w").write(json.dumps(dados) if not isinstance(dados, str) else dados)


def mundo(pasta):
    os.makedirs(pasta + "/world-test/region", exist_ok=True)
    open(pasta + "/world-test/level.dat", "w").write("x")


def mapa(minerio=100, lingote=0, carvao=50, pedra=256):
    return {"15:0": minerio, "265:0": lingote, "263:0": carvao, "4:0": pedra}


def contagem(**k):
    c = dict(sitios_tiles=2358, sitios_chao=364, ctl_itens=1731, ctl_mapa=mapa(), carga_mapa=mapa(), carga_tiles=417, carga_itens=5824)
    c.update(k)
    return c


def foto(rot, livro=49.6e9, **k):
    f = contagem(rot=rot, livro=livro)
    f.update(k)
    return f


def fazer_bloco(pasta, estado="limpo", horas=3.0, de=None, fotos=None, cont_ok=True, motivo_fim="tempo cumprido", resumo=None, heap=None, conjunto=True, motivo=None):
    """Pasta de saida de um bloco de mentira, como o driver deixa."""
    os.makedirs(pasta, exist_ok=True)
    est = dict(fase="fim", params=dict(modo="paralelo", duracao_s=int((horas or 0) * H), bloco_de=de, carga=dict(ligada=True, bases=2, kits=2)),
               motivo_fim=motivo_fim, falhas=[], alertas=[], horas_servidor_bloco=horas if estado != "cortado" else None,
               jvm_saiu_apos_stop=estado != "cortado", snapshot_ok=estado != "cortado",
               bloco=dict(estado=estado, motivo=motivo or ("tempo cumprido" if estado == "limpo" else "x")),
               inicio=dict(elegiveis=4, com_tile=10, lotes=4, tiles_lote=132), conjunto_elegivel=dict(ok=conjunto, msg="m"))
    if estado != "cortado":
        est["snapshot"] = pasta + "/snap"
        mundo(pasta + "/snap")
        open(pasta + "/snap/COMPLETO", "w").write("ok")
    if de:
        est["continuidade"] = dict(ok=cont_ok, bloco_anterior=de, referencia="contagem_mundo_parado", itens=[["itens em tiles dos sitios", cont_ok, "d"]])
    escrever(pasta + "/estado.json", est)
    fotos = fotos if fotos is not None else [foto("t0"), foto("h01"), foto("final")]
    escrever(pasta + "/fotos/fotos.jsonl", "\n".join(json.dumps(f) for f in fotos) + "\n")
    heap = heap if heap is not None else [1500, 1510, 1520]
    escrever(pasta + "/series.jsonl", "\n".join(json.dumps(dict(rotulo="p%d" % i, decorrido_s=i * 1800, memoria=dict(vivos_bytes=v * 2 ** 20))) for i, v in enumerate(heap)) + "\n")
    escrever(pasta + "/resumo.txt", resumo if resumo is not None else
             "%-34s %s  %s\n%-34s %s  %s\n" % ("cumpriu a duracao do bloco", "PASSOU", "d", "continuidade entre blocos", "PASSOU" if cont_ok else "FALHOU", "d"))
    return pasta


class TesteGuardaDoUptime(unittest.TestCase):
    V, S, MIN, BL = 4.25 * H, 40 * 60, 1 * H, 3 * H

    def d(self, uptime_h):
        return B.decidir_guarda(uptime_h * H, self.BL, self.S, self.V, self.MIN)

    def test_cheio(self):
        d = self.d(0.5)                                  # 0,5 + 3 + 0,667 = 4,17 <= 4,25
        self.assertEqual((d["acao"], d["duracao_s"]), ("cheio", 3 * H))
        self.assertEqual(self.d(0.0)["acao"], "cheio")
        self.assertEqual(B.decidir_guarda(self.V - self.BL - self.S, self.BL, self.S, self.V, self.MIN)["acao"], "cheio")      # a borda exata cabe

    def test_encurtado(self):
        d = self.d(2.0)                                  # sobram 4,25 - 2 - 0,667 = 1,583 h = 5700 s >= 1 h
        self.assertEqual((d["acao"], d["duracao_s"]), ("encurtado", 5700))
        d = self.d(1.0)                                  # 2,583 h cabem, menos que 3 h
        self.assertEqual(d["acao"], "encurtado")
        self.assertEqual(d["duracao_s"] % 60, 0)
        self.assertLess(d["duracao_s"], self.BL)
        borda = B.decidir_guarda(self.V - self.S - self.MIN, self.BL, self.S, self.V, self.MIN)
        self.assertEqual((borda["acao"], borda["duracao_s"]), ("encurtado", self.MIN))                                         # exatamente o minimo

    def test_espera(self):
        d = self.d(3.0)                                  # cabem 0,583 h < 1 h; uptime 3 h nao passou da vida + 30 min
        self.assertEqual((d["acao"], d["duracao_s"]), ("espera", None))
        self.assertEqual(self.d(4.7)["acao"], "espera")                                         # 4,7 h <= 4,25 + 0,5
        self.assertEqual(self.d(4.75)["acao"], "espera")                                        # a borda de 30 min ainda espera

    def test_estimativa_errada(self):
        d = self.d(4.8)                                  # passou de 4,25 h + 30 min
        self.assertEqual(d["acao"], "estimativa_errada")
        self.assertEqual(d["duracao_s"], 3 * H)                                                 # roda o bloco CHEIO
        self.assertAlmostEqual(d["vida_s"], 4.8 * H + self.BL + self.S)                         # vida nova = uptime + bloco + sobra
        self.assertGreater(d["vida_s"], self.V)

    def test_minimo_maior_que_o_bloco_nao_trava(self):
        d = B.decidir_guarda(0, 0.5 * H, self.S, self.V, 0.5 * H)
        self.assertEqual(d["acao"], "cheio")


class FakeOps(B.Ops):
    """O executor sem tocar no sistema: relogio, uptime, restauracao e driver de mentira."""

    def __init__(self, uptimes, resultados):
        self.uptimes = list(uptimes)
        self.t = 1_800_000_000.0
        self.resultados = list(resultados)         # um por lancamento: dict(estado, horas) ou 'sem-fechar'
        self.restaurados, self.lancados, self.sonos, self.jvm = [], [], [], []
        self.driver_vivo = False
        self.na_restauracao = None

    def uptime(self):
        return self.uptimes.pop(0) if len(self.uptimes) > 1 else self.uptimes[0]

    def agora(self):
        return self.t

    def dormir(self, s):
        self.sonos.append(s)
        self.t += s

    def jvm_viva(self, copia):
        return self.jvm

    def restaurar(self, copia, snap):
        self.restaurados.append(snap)
        if self.na_restauracao:
            self.na_restauracao()

    def lancar(self, pasta, argv):
        self.lancados.append((pasta, argv))
        res = self.resultados.pop(0)
        if res == "sem-fechar":
            return
        i = argv.index("--bloco-de")
        fazer_bloco(pasta, res["estado"], res.get("horas", 3.0), de=argv[i + 1], motivo_fim=res.get("motivo_fim", "tempo cumprido"), motivo=res.get("motivo"))

    def vivo(self, pasta):
        return self.driver_vivo


def novo_executor(ops, alvo_h=9, **extra):
    d = tempfile.mkdtemp(prefix="p9exec-")
    b1 = fazer_bloco(d + "/teste8-b1", "limpo", 4.0)
    snap1 = d + "/snap-b1"
    mundo(snap1)
    A = dict(raiz=d + "/raiz", copia=d + "/copia", jar="j.jar", alvo_h=alvo_h, bloco_h=3.0, bloco_min_h=1.0, intervalo="30m", vida_h=4.25, sobra_min=40,
             bloco_inicial="%s:4.0:%s" % (b1, snap1), aceitar_falha=[], max_cortados=3, driver_extra=["--modo", "paralelo"])
    A.update(extra)
    os.makedirs(A["copia"])
    return B.Executor(A, ops), A, snap1


class TesteExecutor(unittest.TestCase):
    def roda(self, ops, ex):
        with mock.patch.object(B.P8, "ler_jsonl", side_effect=P8.ler_jsonl):
            return ex.executar(heartbeat=False)

    def estados(self, ex):
        return [(b["nome"], b["estado"]) for b in ex.est["blocos"]]

    def test_dois_blocos_limpos_chegam_ao_alvo_e_escrevem_o_resumo_final(self):
        ops = FakeOps([0.1 * H], [dict(estado="limpo", horas=3.0), dict(estado="limpo", horas=2.0)])
        ex, A, snap1 = novo_executor(ops, alvo_h=9)
        self.assertEqual(self.roda(ops, ex), 0)
        self.assertEqual(self.estados(ex), [("bloco-01", "limpo"), ("bloco-02", "limpo"), ("bloco-03", "limpo")])
        self.assertAlmostEqual(B.somar_horas(ex.est["blocos"]), 9.0)
        self.assertEqual(ops.restaurados[0], snap1)                                            # o 2o parte do snapshot do bloco inicial
        self.assertEqual(ops.restaurados[1], ex.est["blocos"][1]["snapshot"])                  # o 3o, do snapshot do 2o
        self.assertIn("--bloco-de", ops.lancados[0][1])
        self.assertEqual(ops.lancados[0][1][ops.lancados[0][1].index("--duracao") + 1], "10800s")
        self.assertEqual(ops.lancados[1][1][ops.lancados[1][1].index("--duracao") + 1], "7200s")   # o resto: 9 - 4 - 3 = 2 h
        txt = open(A["raiz"] + "/resumo-blocos.txt").read()
        self.assertIn(B.FRASE_FIXA, txt)
        self.assertTrue(os.path.isfile(A["raiz"] + "/progresso.txt"))

    def test_bloco_cortado_nao_soma_e_o_proximo_recomeca_do_mesmo_snapshot(self):
        ops = FakeOps([0.1 * H], [dict(estado="cortado", horas=None, motivo_fim="servidor morreu"), dict(estado="limpo", horas=3.0)])
        ex, A, snap1 = novo_executor(ops, alvo_h=7)
        self.assertEqual(self.roda(ops, ex), 0)
        self.assertEqual(self.estados(ex), [("bloco-01", "limpo"), ("bloco-02", "cortado"), ("bloco-03", "limpo")])
        self.assertEqual(ops.restaurados, [snap1, snap1])                                      # os dois partem do mesmo snapshot
        self.assertAlmostEqual(B.somar_horas(ex.est["blocos"]), 7.0)                           # o cortado nao soma
        self.assertIsNone(ex.est["blocos"][1]["snapshot"])
        self.assertTrue(ex.est["blocos"][2]["pasta"].endswith("bloco-03"))                     # pasta nova

    def test_cortes_demais_seguidos_param(self):
        ops = FakeOps([0.1 * H], [dict(estado="cortado", horas=None)] * 3)
        ex, A, _ = novo_executor(ops, alvo_h=20, max_cortados=3)
        self.assertEqual(self.roda(ops, ex), 4)
        self.assertEqual(len(ops.lancados), 3)

    def test_bloco_com_falha_para_o_executor_e_so_segue_depois_de_aceito(self):
        ops = FakeOps([0.1 * H], [dict(estado="falhou", horas=3.0), dict(estado="limpo", horas=3.0)])
        ex, A, _ = novo_executor(ops, alvo_h=10)
        self.assertEqual(self.roda(ops, ex), 3)                                                # para; nao lanca outro
        self.assertEqual(len(ops.lancados), 1)
        self.assertEqual(self.estados(ex)[-1], ("bloco-02", "falhou"))
        self.assertIn("COM FALHA", open(A["raiz"] + "/eventos.log").read())
        # rodar de novo sem aceitar: continua parado, sem lancar nada
        ex2 = B.Executor(A, ops)
        self.assertEqual(self.roda(ops, ex2), 3)
        self.assertEqual(len(ops.lancados), 1)
        # aceitando: as horas somam (4 + 3) e o proximo parte do snapshot do bloco com falha
        A2 = dict(A, aceitar_falha=[2])
        ex3 = B.Executor(A2, ops)
        self.assertEqual(self.roda(ops, ex3), 0)
        self.assertEqual(self.estados(ex3), [("bloco-01", "limpo"), ("bloco-02", "falhou"), ("bloco-03", "limpo")])
        self.assertEqual(ops.restaurados[-1], ex3.est["blocos"][1]["snapshot"])
        self.assertAlmostEqual(B.somar_horas(ex3.est["blocos"]), 10.0)

    def test_aceitar_bloco_que_nao_falhou_e_erro(self):
        ops = FakeOps([0.1 * H], [])
        ex, A, _ = novo_executor(ops, aceitar_falha=[1])
        self.assertEqual(self.roda(ops, ex), 2)

    def test_retomada_no_meio_driver_vivo_so_espera(self):
        ops = FakeOps([0.1 * H], [dict(estado="limpo", horas=3.0)])
        ex, A, _ = novo_executor(ops, alvo_h=7)
        ex.registrar_bloco_inicial()
        pasta = A["raiz"] + "/bloco-02"
        ex.est["blocos"].append(dict(n=2, nome="bloco-02", pasta=pasta, estado="rodando", duracao_pedida_s=3 * H, de=ex.est["blocos"][0]["pasta"], horas=None))
        ex.salvar()
        ops.driver_vivo = True
        vivo_antes = []

        def dormir(s):                               # depois de 2 esperas o driver "termina": escreve o resultado
            ops.sonos.append(s)
            vivo_antes.append(1)
            if len(vivo_antes) == 2:
                ops.driver_vivo = False
                fazer_bloco(pasta, "limpo", 3.0, de=ex.est["blocos"][0]["pasta"])
        ops.dormir = dormir
        ex2 = B.Executor(A, ops)
        self.assertEqual(self.roda(ops, ex2), 0)
        self.assertEqual(ops.restaurados, [])                                                  # NAO restaura por cima de um bloco em andamento
        self.assertEqual(ops.lancados, [])                                                     # e nao lanca outro driver
        self.assertEqual(self.estados(ex2), [("bloco-01", "limpo"), ("bloco-02", "limpo")])

    def test_retomada_driver_morto_sem_fechar_relanca_na_mesma_pasta(self):
        ops = FakeOps([0.1 * H], ["sem-fechar", dict(estado="cortado", horas=None)])
        ex, A, snap1 = novo_executor(ops, alvo_h=7, max_cortados=1)
        ex.registrar_bloco_inicial()
        pasta = A["raiz"] + "/bloco-02"
        ex.est["blocos"].append(dict(n=2, nome="bloco-02", pasta=pasta, estado="rodando", duracao_pedida_s=3 * H, de=ex.est["blocos"][0]["pasta"], horas=None))
        ex.salvar()
        ex2 = B.Executor(A, ops)
        self.assertEqual(self.roda(ops, ex2), 4)                                               # (1 corte seguido: para)
        self.assertEqual([p for p, _ in ops.lancados], [pasta, pasta])                         # relancou na MESMA pasta
        self.assertEqual(ops.restaurados, [])
        self.assertEqual(self.estados(ex2)[1], ("bloco-02", "cortado"))

    def test_retomada_no_preparo_restaura_de_novo(self):
        ops = FakeOps([0.1 * H], [dict(estado="limpo", horas=3.0)])
        ex, A, snap1 = novo_executor(ops, alvo_h=7)
        ex.registrar_bloco_inicial()
        ex.est["blocos"].append(dict(n=2, nome="bloco-02", pasta=A["raiz"] + "/bloco-02", estado="preparando", horas=None))
        ex.salvar()
        self.assertEqual(self.roda(ops, B.Executor(A, ops)), 0)
        self.assertEqual(ops.restaurados, [snap1])
        self.assertEqual(len([b for b in B.Executor(A, ops).est["blocos"] if b["nome"] == "bloco-02"]), 1)      # nao duplicou a entrada

    def test_jvm_viva_da_copia_e_erro_sem_restaurar_e_sem_kill(self):
        ops = FakeOps([0.1 * H], [dict(estado="limpo")])
        ops.jvm = [4242]
        ex, A, _ = novo_executor(ops)
        with mock.patch.object(B.subprocess, "run") as run, mock.patch.object(B.os, "kill", create=True) as kill:
            rc = self.roda(ops, ex)
        self.assertEqual(rc, 2)
        self.assertEqual(ops.restaurados, [])
        self.assertEqual(ops.lancados, [])
        run.assert_not_called()
        kill.assert_not_called()
        self.assertIn("JVM viva", ex.est["erro"])
        self.assertIn("nao uso kill", ex.est["erro"])

    def test_guarda_na_pratica_espera_e_depois_roda(self):
        # uptime 3,5 h (cabem 0,6 h: espera), 3,5 h + 5 min, depois o container reiniciou (0,05 h): roda o bloco cheio
        ops = FakeOps([3.5 * H, 3.5 * H, 3.583 * H, 3.583 * H, 0.05 * H], [dict(estado="limpo", horas=3.0)])
        ex, A, _ = novo_executor(ops, alvo_h=7)
        self.assertEqual(self.roda(ops, ex), 0)
        self.assertEqual(ops.sonos.count(300), 2)                                              # esperou de 5 em 5 min
        ev = open(A["raiz"] + "/eventos.log").read()
        self.assertEqual(ev.count("decisao: espera"), 2)
        self.assertIn("decisao: cheio", ev)

    def test_guarda_encurta_o_bloco_que_vai_para_o_driver(self):
        ops = FakeOps([2.0 * H], [dict(estado="limpo", horas=1.5)])
        ex, A, _ = novo_executor(ops, alvo_h=9)
        ex.registrar_bloco_inicial()
        ex.est["blocos"][0]["horas"] = 8.0                  # ja somou 8 h: so falta 1 h, abaixo do bloco
        ex.salvar()
        self.roda(ops, B.Executor(A, ops))
        argv = ops.lancados[0][1]
        self.assertEqual(argv[argv.index("--duracao") + 1], "3600s")                           # pediu 1 h (o que falta), cabe

    def test_estimativa_errada_aumenta_a_vida_e_roda_cheio(self):
        ops = FakeOps([5.0 * H], [dict(estado="limpo", horas=3.0)])
        ex, A, _ = novo_executor(ops, alvo_h=7)
        self.assertEqual(self.roda(ops, ex), 0)
        argv = ops.lancados[0][1]
        self.assertEqual(argv[argv.index("--duracao") + 1], "10800s")
        self.assertAlmostEqual(ex.est["vida_h_efetiva"], 5.0 + 3.0 + 40 / 60.0, places=3)
        self.assertEqual(len(ex.est["estimativas_erradas"]), 1)
        self.assertIn("estimativa estava errada", open(A["raiz"] + "/eventos.log").read())
        self.assertAlmostEqual(json.load(open(A["raiz"] + "/blocos.json"))["vida_h_efetiva"], 5.0 + 3.0 + 40 / 60.0, places=3)      # persistiu

    def test_amostra_da_vida_do_container(self):
        ops = FakeOps([1.0 * H], [])
        ex, A, _ = novo_executor(ops)
        ex.registrar_vida()                                                     # 1o boot visto
        boot1 = ex.est["boot_visto"]
        ops.t += 2 * H
        ex.batimento_uma_vez()                                                  # batimento 2 h depois
        ops.t += 600
        ops.uptimes = [0.05 * H]                                                # o container reiniciou: uptime pequeno
        ex2 = B.Executor(A, ops)
        ex2.registrar_vida()
        self.assertEqual(len(ex2.est["vidas"]), 1)
        self.assertAlmostEqual(ex2.est["vidas"][0]["vida_h"], 3.0, places=1)         # do boot (1 h antes) ate o batimento (2 h depois)
        self.assertNotEqual(ex2.est["boot_visto"], boot1)

    def test_parar_pede_para_sair_entre_blocos(self):
        ops = FakeOps([0.1 * H], [dict(estado="limpo")])
        ex, A, _ = novo_executor(ops)
        open(A["raiz"] + "/PARAR", "w").close()
        self.assertEqual(self.roda(ops, ex), 0)
        self.assertEqual(ops.lancados, [])


class TesteClassificacao(unittest.TestCase):
    def test_classificar_bloco(self):
        base = dict(motivo_fim="tempo cumprido", jvm_saiu_apos_stop=True, snapshot_ok=True, falhas=[])
        self.assertEqual(P8.classificar_bloco(dict(base), True)[0], "limpo")
        self.assertEqual(P8.classificar_bloco(dict(base), False)[0], "falhou")
        self.assertEqual(P8.classificar_bloco(dict(base, falhas=["x"]), True)[0], "falhou")
        self.assertEqual(P8.classificar_bloco(dict(base, jvm_saiu_apos_stop=False), True)[0], "falhou")
        self.assertEqual(P8.classificar_bloco(dict(base, snapshot_ok=False), True)[0], "falhou")
        self.assertEqual(P8.classificar_bloco(dict(base, motivo_fim="servidor morreu"), True)[0], "cortado")
        # PARAR do operador com 'stop' limpo e snapshot: limpo, com as horas parciais (nao se perdem); sem 'stop' limpo ou snapshot: falhou
        op = dict(base, motivo_fim="pedido do operador (arquivo PARAR)")
        self.assertEqual(P8.classificar_bloco(op, True)[0], "limpo")
        self.assertEqual(P8.classificar_bloco(dict(op, jvm_saiu_apos_stop=False), True)[0], "falhou")
        self.assertEqual(P8.classificar_bloco(dict(op, snapshot_ok=False), True)[0], "falhou")
        self.assertEqual(P8.classificar_bloco(dict(op, falhas=["x"]), True)[0], "falhou")
        self.assertEqual(P8.classificar_bloco(dict(base, queda_jvm=True, motivo_fim="servidor morreu"), True)[0], "falhou")      # queda real: nunca cortado
        self.assertEqual(P8.classificar_bloco(dict(base, motivo_fim="disco"), True)[0], "falhou")
        self.assertEqual(P8.classificar_bloco(dict(base, cortado_motivo="servidor morto na retomada"), True)[0], "cortado")

    def test_classificar_pasta(self):
        d = tempfile.mkdtemp(prefix="p9cl-")
        self.assertEqual(B.classificar_pasta(d + "/nada")[0], "incompleto")
        fazer_bloco(d + "/l", "limpo")
        self.assertEqual(B.classificar_pasta(d + "/l")[0], "limpo")
        fazer_bloco(d + "/c", "cortado")
        self.assertEqual(B.classificar_pasta(d + "/c")[0], "cortado")
        fazer_bloco(d + "/f", "falhou")
        self.assertEqual(B.classificar_pasta(d + "/f")[0], "falhou")
        fazer_bloco(d + "/s", "limpo")
        os.remove(d + "/s/snap/COMPLETO")                                      # limpo sem snapshot completo nao vale
        self.assertEqual(B.classificar_pasta(d + "/s")[0], "falhou")
        est = json.load(open(d + "/l/estado.json"))
        est["fase"] = "rodando"
        escrever(d + "/l/estado.json", est)
        self.assertEqual(B.classificar_pasta(d + "/l")[0], "incompleto")

    def test_bloco_inicial(self):
        self.assertEqual(B.parse_bloco_inicial("/a/b:4.0:/c/d"), ("/a/b", 4.0, "/c/d"))
        self.assertEqual(B.parse_bloco_inicial("/a:b/x:4.0:/c"), ("/a:b/x", 4.0, "/c"))
        with self.assertRaises(ValueError):
            B.parse_bloco_inicial("so-a-pasta")


class TesteContinuidade(unittest.TestCase):
    def cmp(self, ref=None, t0=None, livro=49.6e9, carga=True):
        ref = ref or contagem()
        t0 = t0 or foto("t0")
        itens = P8.comparar_continuidade(ref, t0, livro, carga)
        return all(i[1] for i in itens), {n: ok for n, ok, _ in itens}

    def test_bate(self):
        ok, itens = self.cmp()
        self.assertTrue(ok)
        self.assertEqual(len(itens), 6)

    def test_carvao_caindo_passa(self):
        self.assertTrue(self.cmp(t0=foto("t0", ctl_mapa=mapa(carvao=40), carga_mapa=mapa(carvao=47)))[0])

    def test_carvao_subindo_falha(self):
        ok, it = self.cmp(t0=foto("t0", ctl_mapa=mapa(carvao=51)))
        self.assertFalse(ok)
        self.assertFalse(it["controle itens"])
        ok, it = self.cmp(t0=foto("t0", carga_mapa=mapa(carvao=51)))
        self.assertFalse(it["carga itens"])

    def test_minerio_diferente_falha(self):
        self.assertFalse(self.cmp(t0=foto("t0", ctl_mapa=mapa(minerio=99)))[0])
        self.assertFalse(self.cmp(t0=foto("t0", carga_mapa=mapa(minerio=99, lingote=0)))[0])
        self.assertTrue(self.cmp(t0=foto("t0", carga_mapa=mapa(minerio=60, lingote=40)))[0])             # fundicao 1 para 1 passa

    def test_item_novo_ou_perdido_falha(self):
        m = mapa()
        m["331:0"] = 1
        self.assertFalse(self.cmp(t0=foto("t0", ctl_mapa=m))[0])

    def test_livro_caixa_diferente_falha(self):
        ok, it = self.cmp(livro=49.6e9 + 1)
        self.assertFalse(ok)
        self.assertFalse(it["livro-caixa do Mekanism"])
        self.assertFalse(self.cmp(livro=None)[0])

    def test_tiles_e_chao_diferentes_falham(self):
        self.assertFalse(self.cmp(t0=foto("t0", sitios_tiles=2357))[0])
        self.assertFalse(self.cmp(t0=foto("t0", sitios_chao=365))[0])
        self.assertFalse(self.cmp(t0=foto("t0", carga_tiles=416))[0])

    def test_sem_leitura_falha_e_sem_carga_nao_exige_carga(self):
        t0 = foto("t0")
        del t0["carga_mapa"]
        self.assertFalse(self.cmp(t0=t0)[0])
        self.assertTrue(self.cmp(t0=t0, carga=False)[0])
        self.assertFalse(self.cmp(ref=dict(sitios_tiles=1))[0])

    def test_referencia_e_a_do_mundo_parado(self):
        a, b, c = dict(x=1), dict(x=2), dict(x=3)
        self.assertEqual(P8.contagem_do_mundo_parado(dict(contagem_mundo_parado=a, contagem_religado=b, contagem_final_completa=c)), (a, "contagem_mundo_parado"))
        self.assertEqual(P8.contagem_do_mundo_parado(dict(contagem_religado=b, contagem_final_completa=c)), (b, "contagem_religado"))
        self.assertEqual(P8.contagem_do_mundo_parado(dict(contagem_final_completa=c)), (c, "contagem_final_completa"))
        self.assertEqual(P8.contagem_do_mundo_parado({}), (None, None))
        fs = [dict(rot="t0", livro=1.0), dict(rot="final", livro=2.0), dict(rot="religar", livro=3.0)]
        self.assertEqual(P8.livro_de_referencia(fs, "contagem_mundo_parado"), (2.0, "final"))        # a foto do religar e posterior ao snapshot
        self.assertEqual(P8.livro_de_referencia(fs, "contagem_religado"), (3.0, "religar"))          # fechamento antigo: o mundo que ficou foi o religado


def novo_driver_bloco(carga=True, anterior=None, fase="preparando"):
    """Driver em modo bloco com um bloco anterior de mentira e a copia com um mundo."""
    d = tempfile.mkdtemp(prefix="p9drv-")
    ant = anterior or d + "/anterior"
    if not os.path.isdir(ant):
        fazer_bloco(ant, "limpo", 3.0)
        est_ant = json.load(open(ant + "/estado.json"))
        est_ant["contagem_mundo_parado"] = contagem()
        est_ant["carga"] = dict(regioes=dict(regioes_novas=2), montagem=dict(nao_colocados_bases=[]))
        escrever(ant + "/estado.json", est_ant)
        escrever(ant + "/carga-plano.json", dict(bases=[dict(nome="CargaA", centro=[1, 2], bot=[3, 4], caixa=[0, 0, 1, 1]), dict(nome="CargaB", centro=[5, 6], bot=[7, 8], caixa=[0, 0, 1, 1])],
                                                  kits=2, ids={"madeira": 1}, esperado_itens={"15:0": 100}, montada=False, feitas=[]))
    P = dict(jar="j", copia=d + "/copia", base=None, modo="paralelo", threads=3, visao=4, andarilhos=4, velocidade=8.0,
             carga=dict(ligada=carga, bases=2, kits=2), duracao_s=3 * H, intervalo_s=1800, religar=False, min_disco_gib=0.0, memoria="1G", raiz="/x",
             bloco_de=ant)
    os.makedirs(P["copia"])
    mundo(P["copia"])
    open(P["copia"] + "/server.properties", "w").write("view-distance=10\n")
    dr = P8.Driver(P, d + "/saida")
    dr.est = dict(versao=1, fase=fase, params=P, alertas=[], falhas=[], grupos={})
    dr.salvar()
    return dr


class TesteModoBlocoNaoRestauraNemMonta(unittest.TestCase):
    def roda_preparo(self, dr, d_reg=None):
        ordem = []
        d_reg = d_reg or dict(elegiveis=4, com_tile=10, tiles_fase=132, lotes=4, tiles_lote=132, modo="paralelo")
        regs = [dict(id=1, x0=1280, x1=1791, z0=0, z1=511, chunks=257, tiles=296)]
        mocks = dict(
            preparar_copia=mock.patch.object(P8.L, "preparar_copia", side_effect=lambda *a, **k: ordem.append("preparar_copia")),
            restaurar=mock.patch.object(P8.r, "restaurar", side_effect=lambda *a, **k: ordem.append("r.restaurar")),
            monta=mock.patch.object(dr, "monta_carga", side_effect=lambda *a, **k: ordem.append("monta_carga")),
            planeja=mock.patch.object(dr, "planejar_carga", side_effect=lambda *a, **k: ordem.append("planejar_carga")))
        patches = [m.start() for m in mocks.values()]
        self.addCleanup(mock.patch.stopall)
        with mock.patch.object(dr, "criar_copia_se_preciso"), mock.patch.object(P8.r, "algum_servidor", return_value=False), \
                mock.patch.object(dr, "ligar", side_effect=lambda *a, **k: ordem.append("liga")), mock.patch.object(P8.L, "conferir_visao_arquivo", return_value=True), \
                mock.patch.object(P8.L, "fixar_visao", side_effect=lambda *a, **k: ordem.append("fixa-visao")), \
                mock.patch.object(dr, "sobe_sitios", side_effect=lambda t: ordem.append("bots-sitios") or (True, True)), \
                mock.patch.object(P8.L, "conferir_visao_jogo", return_value=True), \
                mock.patch.object(dr, "registra_inicio", side_effect=lambda s="": ordem.append("registra" + s) or (dict(d_reg), dict(d_reg), regs, ["m"])), \
                mock.patch.object(dr, "sobe_carga", side_effect=lambda: ordem.append("bots-carga") or True), mock.patch.object(dr, "pausa"), \
                mock.patch.object(dr, "sobe_andarilhos", side_effect=lambda: ordem.append("andarilhos") or True), \
                mock.patch.object(dr, "jfr_inicia", side_effect=lambda: ordem.append("jfr")), mock.patch.object(P8.time, "sleep"):
            dr.preparar_e_subir()
        return ordem, patches

    def test_preparo_em_bloco_nao_chama_restaurar_nem_planejar_nem_montar(self):
        dr = novo_driver_bloco()
        ordem, _ = self.roda_preparo(dr)
        for proibido in ("preparar_copia", "r.restaurar", "monta_carga", "planejar_carga"):
            self.assertNotIn(proibido, ordem)
        self.assertEqual(ordem, ["fixa-visao", "liga", "bots-sitios", "bots-carga", "registra", "andarilhos", "jfr"])
        self.assertEqual(dr.est["fase"], "rodando")
        self.assertTrue(dr.est["conjunto_elegivel"]["ok"])
        self.assertTrue(dr.est["carga"]["montada"])
        self.assertEqual(dr.est["carga"]["feitas"], ["CargaA", "CargaB"])
        self.assertEqual(dr.est["carga"]["regioes"]["regioes_novas"], 2)                         # veio do estado do bloco anterior
        self.assertTrue(os.path.isfile(dr.saida + "/carga-plano.json"))                          # copiou o plano
        self.assertTrue(os.path.isfile(dr.copia + "/world-test/level.dat"))                      # o mundo ficou como estava
        self.assertIn("hoshiestar.yml", os.listdir(dr.copia))

    def test_conjunto_diferente_continua_sendo_alerta_e_falha(self):
        dr = novo_driver_bloco()
        self.roda_preparo(dr, dict(elegiveis=5, com_tile=10, tiles_fase=156, lotes=5, tiles_lote=156, modo="paralelo"))
        self.assertFalse(dr.est["conjunto_elegivel"]["ok"])
        self.assertTrue(any("conjunto elegivel" in f for f in dr.est["falhas"]))
        self.assertTrue(any("conjunto elegivel" in a for a in dr.est["alertas"]))

    def test_chamar_restaurar_ou_montar_ou_planejar_em_bloco_e_erro_fatal_antes_de_tocar_o_mundo(self):
        dr = novo_driver_bloco()
        with mock.patch.object(P8.L, "preparar_copia") as pc, mock.patch.object(P8.r, "restaurar") as rr, mock.patch.object(P8.r, "cmd") as cmd, \
                mock.patch.object(P8.CG, "enviar_em_blocos") as env:
            for chamada in (lambda: dr.restaurar_base("yml"), dr.monta_carga, dr.planejar_carga):
                with self.assertRaises(SystemExit) as e:
                    chamada()
                self.assertEqual(e.exception.code, 2)
            pc.assert_not_called()
            rr.assert_not_called()
            cmd.assert_not_called()
            env.assert_not_called()
        self.assertEqual(len([f for f in dr.est["falhas"] if "MODO BLOCO" in f]), 3)
        self.assertTrue(os.path.isfile(dr.copia + "/world-test/level.dat"))

    def test_fora_do_modo_bloco_continua_restaurando(self):
        dr = novo_driver_bloco()
        dr.P["bloco_de"] = None
        with mock.patch.object(P8.L, "preparar_copia") as pc:
            dr.restaurar_base("yml")
        pc.assert_called_once()

    def test_sem_mundo_na_copia_ou_sem_bloco_anterior_e_erro(self):
        dr = novo_driver_bloco()
        os.remove(dr.copia + "/world-test/level.dat")
        with self.assertRaises(SystemExit):
            dr.preparar_bloco_offline()
        dr = novo_driver_bloco()
        dr.P["bloco_de"] = dr.saida + "/nao-existe"
        with self.assertRaises(SystemExit):
            dr.preparar_bloco_offline()

    def test_opcoes(self):
        ap = P8.criar_parser()
        a = ap.parse_args(["/s", "--jar", "j", "--copia", "c", "--bloco-de", "/ant"])
        P = P8.montar_parametros(a)
        self.assertEqual(P["bloco_de"], "/ant")
        self.assertIsNone(P["base"])
        self.assertFalse(P["religar"])                                            # modo bloco: sem religar no fim
        P2 = P8.montar_parametros(ap.parse_args(["/s", "--jar", "j", "--copia", "c", "--bloco-de", "/ant", "--religar-no-fim"]))
        self.assertTrue(P2["religar"])
        P3 = P8.montar_parametros(ap.parse_args(["/s", "--jar", "j", "--copia", "c", "--base", "/b"]))
        self.assertTrue(P3["religar"])                                            # fora do modo bloco: como sempre
        self.assertIsNone(P3["bloco_de"])

    def test_main_em_bloco_nao_exige_base_mas_fora_dele_exige(self):
        d = tempfile.mkdtemp(prefix="p9main-")
        with self.assertRaises(SystemExit) as e:
            P8.main([d + "/s1", "--jar", "j.jar", "--copia", d + "/c"])
        self.assertIn("faltou --base", str(e.exception))
        with self.assertRaises(SystemExit) as e:
            P8.main([d + "/s2", "--jar", "j.jar", "--copia", d + "/c", "--bloco-de", d + "/ant"])
        self.assertNotIn("faltou --base", str(e.exception))


class TesteContinuidadeNoDriver(unittest.TestCase):
    def roda(self, **k_t0):
        dr = novo_driver_bloco()
        dr.est["carga"] = dict(montada=True, bases=[dict(nome="CargaA")])
        escrever(dr.saida + "/fotos/fotos.jsonl", json.dumps(foto("t0", **k_t0)) + "\n")
        ant = dr.P["bloco_de"]
        # o bloco anterior: ultima foto (final) com o livro de referencia
        return dr, dr.checar_continuidade()

    def test_t0_igual_ao_mundo_parado_passa(self):
        dr, ok = self.roda()
        self.assertTrue(ok)
        self.assertTrue(dr.est["continuidade"]["ok"])
        self.assertEqual(dr.est["continuidade"]["referencia"], "contagem_mundo_parado")
        self.assertEqual(dr.est["falhas"], [])

    def test_diferenca_vira_falha(self):
        dr, ok = self.roda(sitios_tiles=2300)
        self.assertFalse(ok)
        self.assertTrue(any("continuidade entre blocos" in f for f in dr.est["falhas"]))

    def test_livro_diferente_vira_falha(self):
        dr, ok = self.roda(livro=1.0)
        self.assertFalse(ok)

    def test_resumo_mostra_o_criterio_novo(self):
        dr, ok = self.roda(sitios_tiles=2300)
        txt = P8.resumir(dr.saida)
        linha = next(l for l in txt.splitlines() if l.startswith("continuidade entre blocos"))
        self.assertIn("FALHOU", linha)
        dr2, ok2 = self.roda()
        linha2 = next(l for l in P8.resumir(dr2.saida).splitlines() if l.startswith("continuidade entre blocos"))
        self.assertIn("PASSOU", linha2)
        self.assertIn("duracao do bloco", P8.resumir(dr2.saida))

    def test_sem_conferencia_o_criterio_falha(self):
        dr = novo_driver_bloco()
        txt = P8.resumir(dr.saida)
        self.assertIn("FALHOU", next(l for l in txt.splitlines() if l.startswith("continuidade entre blocos")))


class TesteRetomadaEmBloco(unittest.TestCase):
    def retoma(self, fase, pid=None, **est_extra):
        dr = novo_driver_bloco(fase=fase)
        dr.est.update(est_extra)
        dr.salvar()
        with mock.patch.object(dr, "pid", return_value=pid), mock.patch.object(dr, "religar") as rel, mock.patch.object(dr, "ligar") as lig, \
                mock.patch.object(dr, "fechar") as fec, mock.patch.object(P8.r, "restaurar") as rest, mock.patch.object(P8.L, "preparar_copia") as pc, \
                mock.patch.object(P8.r, "parar") as parar, mock.patch.object(dr, "sair_bots"):
            pronto = dr.retomar()
        return dr, pronto, dict(rel=rel, lig=lig, fec=fec, rest=rest, pc=pc, parar=parar)

    def test_servidor_morto_em_rodando_marca_cortado_e_nao_religa(self):
        dr, pronto, m = self.retoma("rodando", t0=1.0, fotos_feitas=2, prox_k=2)
        self.assertTrue(pronto)
        self.assertEqual(dr.est["fase"], "fim")
        self.assertEqual(dr.est["bloco"]["estado"], "cortado")
        for k in ("rel", "lig", "fec", "rest", "pc"):
            m[k].assert_not_called()                                                              # nao religa, nao liga, nao fecha com boot, nao restaura
        txt = open(dr.saida + "/resumo.txt").read()
        self.assertIn("BLOCO: CORTADO", txt)
        self.assertIn("servidor morto na retomada", txt)
        est = json.load(open(dr.saida + "/estado.json"))
        self.assertEqual(est["bloco"]["estado"], "cortado")
        self.assertEqual(B.classificar_pasta(dr.saida)[0], "cortado")
        self.assertTrue(os.path.isfile(dr.copia + "/world-test/level.dat"))                       # nao mexeu no mundo (o executor o descarta)

    def test_servidor_vivo_em_rodando_segue_como_sempre(self):
        dr, pronto, m = self.retoma("rodando", pid=123)
        self.assertTrue(pronto)
        self.assertEqual(dr.est["fase"], "rodando")
        self.assertEqual(dr.est["pid"], 123)

    def test_cortado_no_preparo_nao_refaz_o_preparo(self):
        dr, pronto, m = self.retoma("subindo")
        self.assertTrue(pronto)                                                                   # fora do modo bloco devolveria False (refaz o preparo)
        self.assertEqual(dr.est["bloco"]["estado"], "cortado")
        m["pc"].assert_not_called()
        m["rel"].assert_not_called()

    def test_preparo_com_servidor_vivo_para_com_stop_e_corta(self):
        dr, pronto, m = self.retoma("preparando", pid=77)
        m["parar"].assert_called_once()
        self.assertEqual(dr.est["bloco"]["estado"], "cortado")

    def test_fechando_com_servidor_morto_sem_stop_confirmado_e_cortado(self):
        dr, pronto, m = self.retoma("parando")
        self.assertEqual(dr.est["bloco"]["estado"], "cortado")

    def test_fechando_com_stop_ja_confirmado_continua_o_fechamento(self):
        dr, pronto, m = self.retoma("parando", jvm_saiu_apos_stop=True)
        self.assertTrue(pronto)
        self.assertEqual(dr.est["fase"], "parando")

    def test_fora_do_modo_bloco_o_comportamento_de_hoje_continua(self):
        dr = novo_driver_bloco(fase="rodando")
        dr.P["bloco_de"] = None
        with mock.patch.object(dr, "pid", return_value=None):
            self.assertTrue(dr.retomar())
        self.assertEqual(dr.est["fase"], "rodando")
        self.assertEqual(dr.est["motivo_fim"], "servidor morreu")
        self.assertTrue(any("MORREU" in f or "nao esta viva" in f for f in dr.est["falhas"]))

    def test_jvm_que_morre_com_o_driver_vivo_em_bloco_e_falha_e_nao_corte(self):
        dr = novo_driver_bloco(fase="rodando")
        dr.est["motivo_fim"] = "servidor morreu"
        with mock.patch.object(dr, "religar") as rel, mock.patch.object(P8.r, "guardar") as g, mock.patch.object(dr, "sair_bots"):
            dr.fechar("servidor morreu")
        rel.assert_not_called()
        g.assert_not_called()
        self.assertEqual(dr.est["bloco"]["estado"], "falhou")


class TesteFimDoBloco(unittest.TestCase):
    def fecha(self, jvm_saiu=True, religar=False):
        dr = novo_driver_bloco(fase="rodando")
        dr.P["religar"] = religar
        dr.est.update(t0=time_agora() - 3 * H, motivo_fim="tempo cumprido", prox_k=7, fotos_feitas=7)
        guardados = []

        def guardar(copia, saida):
            guardados.append(saida)
            mundo(os.path.dirname(saida))
            os.rename(os.path.dirname(saida) + "/world-test", saida) if not os.path.isdir(saida) else None
        cont = contagem()
        with mock.patch.object(dr, "pid", return_value=None), mock.patch.object(dr, "periodo"), mock.patch.object(dr, "sair_bots"), \
                mock.patch.object(P8.os, "sync"), mock.patch.object(P8.r, "parar", return_value=True), mock.patch.object(P8.r, "pids_da", return_value=[] if jvm_saiu else [9]), \
                mock.patch.object(P8.r, "guardar", side_effect=guardar), mock.patch.object(P8.PF, "contar_mundo", return_value=dict(cont)), \
                mock.patch.object(P8.CG, "contar_carga", return_value=dict(carga_mapa=mapa(), carga_tiles=417)), \
                mock.patch.object(P8, "resumir_ex", return_value=("resumo\n", True)), mock.patch.object(dr, "religar") as rel, \
                mock.patch.object(P8.time, "sleep"), mock.patch.object(P8, "varrer_log", return_value=(dict.fromkeys(P8.CHAVES_LOG, 0), [], 0)), \
                mock.patch.object(P8.shutil, "copyfileobj"), mock.patch.object(P8.gzip, "open", mock.mock_open()), mock.patch("builtins.print"):
            open(dr.cl, "wb").write(b"x")
            dr.est["carga"] = dict(montada=True, bases=[dict(nome="A")])
            dr.fechar("tempo cumprido")
        return dr, guardados, rel

    def test_guarda_snapshot_horas_e_contagem_e_nao_religa(self):
        dr, guardados, rel = self.fecha()
        self.assertEqual(guardados, [dr.saida + "/snap/world-test"])
        self.assertTrue(os.path.isfile(dr.saida + "/snap/COMPLETO"))
        self.assertTrue(dr.est["snapshot_ok"])
        self.assertEqual(dr.est["snapshot"], dr.saida + "/snap")
        self.assertAlmostEqual(dr.est["horas_servidor_bloco"], 3.0, places=2)
        self.assertEqual(dr.est["contagem_mundo_parado"]["sitios_tiles"], 2358)
        self.assertEqual(dr.est["contagem_mundo_parado"]["carga_tiles"], 417)
        rel.assert_not_called()
        self.assertEqual(dr.est["fase"], "fim")
        self.assertEqual(dr.est["bloco"]["estado"], "limpo")
        self.assertEqual(B.classificar_pasta(dr.saida)[0], "limpo")

    def test_jvm_que_nao_saiu_nao_marca_o_snapshot_completo(self):
        dr, guardados, rel = self.fecha(jvm_saiu=False)
        self.assertFalse(dr.est["snapshot_ok"])
        self.assertFalse(os.path.isfile(dr.saida + "/snap/COMPLETO"))
        self.assertEqual(dr.est["bloco"]["estado"], "falhou")

    def test_religar_no_fim_religa(self):
        dr, guardados, rel = self.fecha(religar=True)
        rel.assert_called_once()


class TesteCorrecoesDaRevisao(unittest.TestCase):
    """Cada teste aqui FALHA sem a correcao correspondente (achados da revisao do teste 8 em blocos)."""

    # ---- importante 1: horas infladas na retomada do fechamento
    def fecha_retomado(self, **est_extra):
        dr = novo_driver_bloco(fase="parando")
        agora = time_agora()
        # o 1o fechamento pediu o 'stop' 3 h depois do t0 e a JVM saiu; o container caiu na copia do snapshot e voltou 2 h depois
        dr.est.update(t0=agora - 5 * H, t_stop_pedido=agora - 2 * H, horas_servidor_bloco=3.0, jvm_saiu_apos_stop=True, motivo_fim="tempo cumprido",
                      prox_k=7, fotos_feitas=7)
        dr.est.update(est_extra)
        dr.salvar()
        return dr

    def roda_fechar(self, dr, religar=False, **patches):
        dr.P["religar"] = religar
        guardados = []

        def guardar(copia, saida):
            guardados.append(saida)
            mundo(os.path.dirname(saida))
            os.rename(os.path.dirname(saida) + "/world-test", saida) if not os.path.isdir(saida) else None
        with mock.patch.object(dr, "pid", return_value=None), mock.patch.object(dr, "sair_bots"), mock.patch.object(P8.os, "sync"), mock.patch.object(P8.r, "parar", return_value=True) as parar, \
                mock.patch.object(P8.r, "pids_da", return_value=[]), mock.patch.object(P8.r, "guardar", side_effect=guardar) as g, \
                mock.patch.object(P8.PF, "contar_mundo", return_value=dict(contagem())), \
                mock.patch.object(P8.CG, "contar_carga", return_value=dict(carga_mapa=mapa(), carga_tiles=417)), \
                mock.patch.object(P8, "resumir_ex", return_value=("resumo\n", True)), mock.patch.object(dr, "religar") as rel, \
                mock.patch.object(P8.time, "sleep"), mock.patch.object(P8, "varrer_log", return_value=(dict.fromkeys(P8.CHAVES_LOG, 0), [], 0)), \
                mock.patch.object(P8.shutil, "copyfileobj"), mock.patch.object(P8.gzip, "open", mock.mock_open()), mock.patch("builtins.print"):
            open(dr.cl, "wb").write(b"x")
            dr.est["carga"] = dict(montada=True, bases=[dict(nome="A")])
            self.assertTrue(dr.retomar())
            dr.fechar(dr.est.get("motivo_fim") or "retomada no fechamento")
        return guardados, rel, g, parar

    def test_retomada_do_fechamento_nao_infla_as_horas_de_servidor(self):
        dr = self.fecha_retomado()
        self.roda_fechar(dr)
        self.assertAlmostEqual(dr.est["horas_servidor_bloco"], 3.0, places=3)                     # sem a correcao: 5.0 (inclui as 2 h com o container fora)
        self.assertEqual(dr.est["bloco"]["estado"], "limpo")
        self.assertEqual(B.classificar_pasta(dr.saida)[1]["horas"], 3.0)

    def test_primeiro_fechamento_ainda_mede_do_t0_ate_o_stop(self):
        dr = novo_driver_bloco(fase="rodando")
        dr.est.update(t0=time_agora() - 3 * H, motivo_fim="tempo cumprido", prox_k=7, fotos_feitas=7)
        with mock.patch.object(dr, "periodo"):
            self.roda_fechar_novo(dr)
        self.assertAlmostEqual(dr.est["horas_servidor_bloco"], 3.0, places=2)

    def roda_fechar_novo(self, dr):
        dr.P["religar"] = False

        def guardar(copia, saida):
            mundo(os.path.dirname(saida))
            os.rename(os.path.dirname(saida) + "/world-test", saida) if not os.path.isdir(saida) else None
        with mock.patch.object(dr, "pid", return_value=None), mock.patch.object(dr, "sair_bots"), mock.patch.object(P8.os, "sync"), mock.patch.object(P8.r, "parar", return_value=True), \
                mock.patch.object(P8.r, "pids_da", return_value=[]), mock.patch.object(P8.r, "guardar", side_effect=guardar), \
                mock.patch.object(P8.PF, "contar_mundo", return_value=dict(contagem())), mock.patch.object(P8, "resumir_ex", return_value=("resumo\n", True)), \
                mock.patch.object(P8.time, "sleep"), mock.patch("builtins.print"):
            dr.fechar("tempo cumprido")

    # ---- importante 3: religar interrompido nao regrava o snapshot nem marca COMPLETO por cima
    def test_container_reiniciado_durante_o_religar_nao_regrava_o_snapshot(self):
        dr = self.fecha_retomado(fase="religando", snapshot=None, snapshot_ok=True)
        dr.est["snapshot"] = dr.saida + "/snap"
        mundo(dr.saida + "/snap/world-test")
        open(dr.saida + "/snap/COMPLETO", "w").write("ok")
        dr.salvar()
        guardados, rel, g, parar = self.roda_fechar(dr, religar=True)
        self.assertEqual(guardados, [])                                                           # nao copiou o mundo da JVM derrubada por cima
        g.assert_not_called()
        rel.assert_not_called()                                                                   # e nao religou de novo
        self.assertEqual(dr.est["fase"], "fim")
        self.assertEqual(dr.est["bloco"]["estado"], "falhou")                                     # sem a correcao: LIMPO
        self.assertTrue(any("religar foi interrompido" in f for f in dr.est["falhas"]))
        self.assertAlmostEqual(dr.est["horas_servidor_bloco"], 3.0, places=3)
        self.assertTrue(os.path.isfile(dr.saida + "/snap/COMPLETO"))                              # o snapshot de ANTES do religar segue valendo
        self.assertEqual(B.classificar_pasta(dr.saida)[0], "falhou")

    # ---- importante 2: queda real da JVM (driver vivo) = falha com evidencias, nao corte
    def test_queda_real_da_jvm_guarda_console_e_crash_e_falha_o_criterio_sem_crash(self):
        dr = novo_driver_bloco(fase="rodando")
        dr.est.update(t0=time_agora() - 2 * H, prox_k=3, fotos_feitas=3, crash_antes=["velho.txt"])
        os.makedirs(dr.copia + "/crash-reports")
        for n in ("velho.txt", "crash-novo.txt"):
            open(dr.copia + "/crash-reports/" + n, "w").write(n)
        open(dr.copia + "/hs_err_pid42.log", "w").write("hs")
        open(dr.cl, "w").write("[10:00:00] [Server thread/ERROR]: Exception in server tick loop\n")
        with mock.patch.object(dr, "religar") as rel, mock.patch.object(P8.r, "guardar") as g, mock.patch.object(P8.r, "parar") as parar, \
                mock.patch.object(dr, "sair_bots"), mock.patch("builtins.print"):
            dr.est["motivo_fim"] = "servidor morreu"
            dr.est["falhas"].append("A JVM DO SERVIDOR MORREU durante o teste")
            dr.fechar("servidor morreu")
        rel.assert_not_called()
        g.assert_not_called()
        parar.assert_not_called()
        self.assertEqual(dr.est["bloco"]["estado"], "falhou")                                     # sem a correcao: cortado
        self.assertFalse(dr.est["snapshot_ok"])
        self.assertTrue(os.path.isfile(dr.saida + "/console-principal.log.gz"))                   # o console.log fica na pasta do bloco
        self.assertTrue(os.path.isfile(dr.saida + "/crash/crash-novo.txt"))                       # o crash-report novo tambem; o velho nao
        self.assertFalse(os.path.exists(dr.saida + "/crash/velho.txt"))
        self.assertTrue(os.path.isfile(dr.saida + "/crash/hs_err_pid42.log"))
        self.assertEqual(dr.est["crash_novos_total"], ["crash-novo.txt"])
        self.assertGreaterEqual(dr.est["acum"]["crash"], 1)
        txt = open(dr.saida + "/resumo.txt").read()
        self.assertIn("FALHOU", next(l for l in txt.splitlines() if l.startswith("sem crash")))   # o criterio e AVALIADO
        self.assertIn("crash-novo.txt", txt)
        self.assertEqual(B.classificar_pasta(dr.saida)[0], "falhou")
        self.assertIsNone(B.classificar_pasta(dr.saida)[1]["horas"])                              # uma queda nao soma horas

    def test_queda_real_para_o_executor_para_julgar_e_nao_e_repetida(self):
        ops = FakeOps([0.1 * H], [dict(estado="falhou", horas=None, motivo_fim="servidor morreu", motivo="a JVM do servidor morreu com o driver vivo")])
        ex, A, _ = novo_executor(ops, alvo_h=9)
        with mock.patch.object(B.P8, "ler_jsonl", side_effect=P8.ler_jsonl):
            self.assertEqual(ex.executar(heartbeat=False), 3)
        self.assertEqual(len(ops.lancados), 1)                                                    # nao recomeca sozinho como se fosse corte
        self.assertEqual(self.estados(ex)[-1], ("bloco-02", "falhou"))
        self.assertAlmostEqual(B.somar_horas(ex.est["blocos"]), 4.0)

    def estados(self, ex):
        return [(b["nome"], b["estado"]) for b in ex.est["blocos"]]

    def test_retomada_depois_de_marcar_a_queda_refaz_so_a_coleta(self):
        dr = novo_driver_bloco(fase="parando")
        dr.est.update(queda_jvm=True, motivo_fim="servidor morreu")
        with mock.patch.object(dr, "pid", return_value=None), mock.patch.object(dr, "religar") as rel, mock.patch.object(dr, "sair_bots"), mock.patch("builtins.print"):
            self.assertTrue(dr.retomar())
        rel.assert_not_called()
        self.assertEqual(dr.est["bloco"]["estado"], "falhou")

    def test_corte_tambem_guarda_o_console_e_os_crash_reports(self):
        dr = novo_driver_bloco(fase="rodando")
        dr.est["crash_antes"] = []
        os.makedirs(dr.copia + "/crash-reports")
        open(dr.copia + "/crash-reports/c1.txt", "w").write("x")
        open(dr.cl, "w").write("linha\n")
        with mock.patch.object(dr, "pid", return_value=None), mock.patch.object(dr, "sair_bots"), mock.patch("builtins.print"):
            self.assertTrue(dr.retomar())
        self.assertEqual(dr.est["bloco"]["estado"], "cortado")
        self.assertTrue(os.path.isfile(dr.saida + "/console-principal.log.gz"))
        self.assertTrue(os.path.isfile(dr.saida + "/crash/c1.txt"))

    # ---- menor: bloco com falha soma as horas desde que acaba (a especificacao); o executor para ate ser aceito
    def test_bloco_com_falha_soma_as_horas_antes_de_ser_aceito(self):
        blocos = [dict(estado="limpo", horas=4.0), dict(estado="falhou", horas=3.0), dict(estado="cortado", horas=None), dict(estado="falhou", horas=None)]
        self.assertAlmostEqual(B.somar_horas(blocos), 7.0)
        ops = FakeOps([0.1 * H], [dict(estado="falhou", horas=3.0)])
        ex, A, _ = novo_executor(ops, alvo_h=10)
        with mock.patch.object(B.P8, "ler_jsonl", side_effect=P8.ler_jsonl):
            self.assertEqual(ex.executar(heartbeat=False), 3)                                     # continua parando para o coordenador julgar
        self.assertAlmostEqual(B.somar_horas(ex.est["blocos"]), 7.0)
        self.assertIsNone(B.ultimo_bom(ex.est["blocos"][1:]))                                     # mas o snapshot do bloco com falha so serve depois de aceito

    # ---- menor: PARAR do operador com 'stop' limpo guarda as horas e o snapshot
    def test_parar_do_operador_vira_limpo_com_horas_parciais_e_para_o_executor(self):
        ops = FakeOps([0.1 * H], [dict(estado="limpo", horas=1.2, motivo_fim="pedido do operador (arquivo PARAR)", motivo="pedido do operador (arquivo PARAR): stop limpo")])
        ex, A, _ = novo_executor(ops, alvo_h=20)
        with mock.patch.object(B.P8, "ler_jsonl", side_effect=P8.ler_jsonl):
            self.assertEqual(ex.executar(heartbeat=False), 0)
        self.assertEqual(self.estados(ex)[-1], ("bloco-02", "limpo"))
        self.assertAlmostEqual(B.somar_horas(ex.est["blocos"]), 5.2)                              # as 1,2 h nao se perdem
        self.assertEqual(len(ops.lancados), 1)                                                    # e o executor para (nao lanca outro bloco)

    def test_parar_do_operador_no_resumo_do_bloco_a_duracao_e_so_informativa(self):
        dr = novo_driver_bloco(fase="rodando")
        dr.est.update(t0=time_agora() - 1 * H, motivo_fim="pedido do operador (arquivo PARAR)", horas_servidor_bloco=1.0, jvm_saiu_apos_stop=True,
                      snapshot_ok=True, prox_k=2, fotos_feitas=2)
        dr.salvar()
        txt, _ = P8.resumir_ex(dr.saida)
        self.assertIn("INFORMATIVO", next(l for l in txt.splitlines() if l.startswith("cumpriu a duracao do bloco")))

    # ---- menor: corrida entre threads no arquivo temporario
    def test_duas_threads_escrevendo_o_mesmo_arquivo_usam_temporarios_diferentes(self):
        import threading
        d = tempfile.mkdtemp(prefix="p9at-")
        alvo = d + "/batimento"
        barreira = threading.Barrier(2, timeout=10)
        real = os.replace
        vistos, erros = [], []

        def replace(a, b):
            vistos.append(a)
            barreira.wait()                                    # as duas threads ja escreveram o temporario antes de qualquer uma trocar
            return real(a, b)

        def escreve(txt):
            try:
                P8.escrever_atomico(alvo, txt)
            except Exception as e:  # noqa: BLE001
                erros.append(e)
        with mock.patch.object(P8.os, "replace", side_effect=replace):
            ts = [threading.Thread(target=escreve, args=(t,)) for t in ("a\n", "b\n")]
            [t.start() for t in ts]
            [t.join(20) for t in ts]
        self.assertEqual(erros, [])                            # sem a correcao: FileNotFoundError na 2a troca
        self.assertEqual(len(set(vistos)), 2)
        self.assertIn(open(alvo).read(), ("a\n", "b\n"))

    def test_erro_de_disco_no_batimento_nao_derruba_o_executor(self):
        ops = FakeOps([1.0 * H], [])
        ex, A, _ = novo_executor(ops)
        with mock.patch.object(B.P8, "escrever_atomico", side_effect=OSError("disco")):
            ex.batimento_uma_vez()                              # nao levanta
        self.assertIn("nao gravei o batimento", open(A["raiz"] + "/eventos.log").read())

    # ---- menor: o driver "vivo" tem de ser o driver DESTA pasta
    def test_cmdline_do_driver_confere_a_pasta(self):
        c = b"python3\0-u\0/x/p8_24h.py\0/raiz/bloco-02\0--jar\0j.jar\0"
        self.assertTrue(B.cmdline_e_do_driver(c, "/raiz/bloco-02"))
        self.assertFalse(B.cmdline_e_do_driver(c, "/raiz/bloco-03"))                              # driver de outra pasta
        self.assertFalse(B.cmdline_e_do_driver(b"sleep\0300\0/raiz/bloco-02\0", "/raiz/bloco-02"))   # pid reaproveitado por outro processo
        self.assertFalse(B.cmdline_e_do_driver(b"python3\0/x/p8_24h.py\0/raiz/bloco-02-outro\0", "/raiz/bloco-02"))

    def test_ops_vivo_com_processo_de_verdade(self):
        import subprocess
        d = tempfile.mkdtemp(prefix="p9vivo-")
        pasta = d + "/bloco-02"
        os.makedirs(pasta)
        p = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(30)", "p8_24h.py", pasta])
        try:
            open(pasta + "/driver.pid", "w").write("%d\n" % p.pid)
            self.assertTrue(B.Ops().vivo(pasta))
            outra = d + "/bloco-03"
            os.makedirs(outra)
            open(outra + "/driver.pid", "w").write("%d\n" % p.pid)                               # o mesmo pid, apontado de outra pasta
            self.assertFalse(B.Ops().vivo(outra))
        finally:
            p.terminate()
            p.wait(10)

    # ---- menor: batimento posterior ao boot nao e "antes do boot"; --copia relativo
    def test_ultimo_batimento_posterior_ao_boot_nao_e_dito_anterior(self):
        ops = FakeOps([1.0 * H], [])
        ex, A, _ = novo_executor(ops)
        ex.batimento_uma_vez()                                  # batimento "agora"; o boot foi 1 h antes: o batimento e do MESMO container
        ex.registrar_vida()
        ev = open(A["raiz"] + "/eventos.log").read()
        self.assertIn("posterior ao boot", ev)
        ops2 = FakeOps([0.01 * H], [])
        ops2.t = ops.t + 5 * H                                  # container novo: o batimento antigo e anterior ao boot dele
        ex2 = B.Executor(A, ops2)
        ex2.registrar_vida()
        self.assertEqual(open(A["raiz"] + "/eventos.log").read().count("posterior ao boot"), 1)

    def test_caminhos_relativos_valem_a_partir_de_onde_o_comando_foi_dado(self):
        a = B.criar_parser().parse_args(["/r", "--copia", "copia", "--jar", "../j.jar", "--bloco-inicial", "teste8:4.0:snap/b1"])
        B.resolver_caminhos(a, "/home/u/trabalho")
        self.assertEqual((a.copia, a.jar), ("/home/u/trabalho/copia", "/home/u/j.jar"))
        self.assertEqual(a.bloco_inicial, "/home/u/trabalho/teste8:4.0:/home/u/trabalho/snap/b1")
        b = B.criar_parser().parse_args(["/r", "--copia", "/abs/copia", "--jar", "/abs/j.jar"])
        B.resolver_caminhos(b, "/qualquer")
        self.assertEqual((b.copia, b.jar), ("/abs/copia", "/abs/j.jar"))


def time_agora():
    import time
    return time.time()


class TesteAgregador(unittest.TestCase):
    def raiz(self, f2_carvao=50, f3_livro=49.6e9, cont3=True, cortado=True):
        d = tempfile.mkdtemp(prefix="p9agr-")
        b1 = fazer_bloco(d + "/b1", "limpo", 4.0, fotos=[foto("t0", ctl_mapa=mapa(carvao=60), carga_mapa=mapa(carvao=60)), foto("final", ctl_mapa=mapa(carvao=55), carga_mapa=mapa(carvao=55))],
                         heap=[1500, 1520, 1530])
        b2 = fazer_bloco(d + "/b2", "limpo", 3.0, de=b1, fotos=[foto("t0", ctl_mapa=mapa(carvao=55), carga_mapa=mapa(carvao=55)),
                                                                 foto("final", ctl_mapa=mapa(carvao=f2_carvao), carga_mapa=mapa(carvao=50))], heap=[1600, 1650, 1700])
        blocos = [dict(n=1, nome="bloco-01", pasta=b1, estado="limpo", horas=4.0, inicial=True),
                  dict(n=2, nome="bloco-02", pasta=b2, estado="limpo", horas=3.0)]
        if cortado:
            bc = fazer_bloco(d + "/bc", "cortado", 0, de=b2, fotos=[foto("t0", livro=1.0)], motivo_fim="servidor morreu", cont_ok=False,
                             resumo="%-34s %s  %s\n" % ("cumpriu a duracao do bloco", "FALHOU", "morreu"))
            blocos.append(dict(n=3, nome="bloco-03", pasta=bc, estado="cortado", horas=None, motivo="servidor morto"))
        b4 = fazer_bloco(d + "/b4", "limpo", 3.0, de=b2, cont_ok=cont3, fotos=[foto("t0", livro=f3_livro, ctl_mapa=mapa(carvao=50), carga_mapa=mapa(carvao=50)),
                                                                                foto("final", livro=f3_livro, ctl_mapa=mapa(carvao=45), carga_mapa=mapa(carvao=45))])
        blocos.append(dict(n=4, nome="bloco-04", pasta=b4, estado="limpo", horas=3.0))
        return blocos

    def texto(self, **k):
        return B.resumo_final(self.raiz(**k), vidas=[dict(boot_anterior="a", ultimo_batimento="b", vida_h=4.3)], alvo_h=24)

    def test_tudo_certo_com_quatro_blocos_um_cortado(self):
        t = self.texto()
        self.assertIn("horas limpas: 10.00 h de 24.00 h pedidas", t)
        self.assertIn("blocos cortados (nao somam): 1", t)
        self.assertIn(B.FRASE_FIXA, t)
        self.assertTrue(t.rstrip().endswith(B.FRASE_FIXA))
        self.assertIn("carvao so cai, controle:  PASSOU  [60, 55, 55, 50, 50, 45]", t)           # o cortado nao entra na cadeia
        self.assertIn("carvao so cai, carga:     PASSOU", t)
        self.assertIn("livro-caixa constante em todos os blocos: PASSOU", t)
        self.assertIn("itens em tiles dos sitios iguais em todos os blocos: PASSOU", t)
        self.assertIn("cadeia dos blocos que valem: PASSOU", t)
        self.assertIn("bloco-01: bloco inicial", t)
        self.assertIn("bloco-04 <- b2: PASSOU", t)
        self.assertIn("MAIOR JANELA CONTINUA: 4.00 h", t)
        self.assertIn("AMOSTRAS DA VIDA", t)
        for sec in ("BLOCOS", "CRITERIOS POR BLOCO", "CONJUNTO ELEGIVEL POR BLOCO", "INCLINACAO DO HEAP POR BLOCO"):
            self.assertIn(sec, t)
        self.assertIn("MiB/h", t)

    def test_carvao_que_sobe_entre_blocos_falha(self):
        t = self.texto(f2_carvao=70)
        self.assertIn("carvao so cai, controle:  FALHOU", t)

    def test_livro_diferente_entre_blocos_falha(self):
        t = self.texto(f3_livro=1.0)
        self.assertIn("livro-caixa constante em todos os blocos: FALHOU", t)

    def test_continuidade_que_falhou_aparece_na_cadeia(self):
        t = self.texto(cont3=False)
        self.assertIn("bloco-04 <- b2: FALHOU", t)
        self.assertIn("cadeia dos blocos que valem: FALHOU", t)

    def test_tabela_de_criterios_le_os_resumos(self):
        t = self.texto()
        linha = next(l for l in t.splitlines() if l.strip().startswith("continuidade entre blocos"))
        self.assertEqual(linha.split()[-4:], ["P", "P", "-", "P"])                    # blocos 1, 2, 3 (cortado, sem a linha) e 4
        t2 = self.texto(cont3=False)
        self.assertEqual(next(l for l in t2.splitlines() if l.strip().startswith("continuidade entre blocos")).split()[-4:], ["P", "P", "-", "F"])
        self.assertEqual(next(l for l in t2.splitlines() if l.strip().startswith("cumpriu a duracao do bloco")).split()[-4:], ["P", "P", "F", "P"])

    def test_tres_blocos_sem_cortado(self):
        t = self.texto(cortado=False)
        self.assertIn("blocos cortados (nao somam): 0", t)
        self.assertIn("blocos limpos: 3", t)

    def test_ler_criterios_do_formato_do_driver(self):
        txt = "x\n%-34s %s  %s\n%-34s %s  %s\n" % ("sem excecao nossa", "PASSOU", "linhas 0", "bots que cairam", "INFORMATIVO", "nenhuma")
        self.assertEqual(B.ler_criterios(txt), [("sem excecao nossa", "PASSOU", "linhas 0"), ("bots que cairam", "INFORMATIVO", "nenhuma")])

    def test_pasta_que_nao_existe_nao_quebra(self):
        t = B.resumo_final([dict(n=1, nome="bloco-01", pasta="/nao/existe", estado="cortado", horas=None)], None, 24)
        self.assertIn(B.FRASE_FIXA, t)


class TesteCorrecoesDaRevisaoConcorrencia(unittest.TestCase):
    """Achados da revisao de concorrencia do teste 8 em blocos. Cada teste FALHA sem a correcao correspondente."""

    def fecha(self, jvm_saiu=True, resumir=None, ordem=None):
        dr = novo_driver_bloco(fase="rodando")
        dr.P["religar"] = False
        dr.est["bloco"] = dict(de=dr.P["bloco_de"], estado="preparando")         # como o preparar_bloco_offline deixa
        dr.est.update(t0=time_agora() - 3 * H, motivo_fim="tempo cumprido", prox_k=7, fotos_feitas=7)
        self.dr = dr
        ordem = ordem if ordem is not None else []
        real_atomico = P8.escrever_atomico

        def guardar(copia, saida):
            ordem.append("guardar")
            mundo(os.path.dirname(saida))

        def atomico(caminho, texto):
            if caminho.endswith("/COMPLETO"):
                ordem.append("COMPLETO")
            real_atomico(caminho, texto)
        with mock.patch.object(dr, "pid", return_value=None), mock.patch.object(dr, "periodo"), mock.patch.object(dr, "sair_bots"), \
                mock.patch.object(P8.os, "sync", side_effect=lambda: ordem.append("sync")), \
                mock.patch.object(P8.r, "parar", return_value=jvm_saiu), mock.patch.object(P8.r, "pids_da", return_value=[] if jvm_saiu else [9]), \
                mock.patch.object(P8.r, "guardar", side_effect=guardar), mock.patch.object(P8.PF, "contar_mundo", return_value=dict(contagem())), \
                mock.patch.object(P8.CG, "contar_carga", return_value=dict(carga_mapa=mapa(), carga_tiles=417)), \
                mock.patch.object(P8, "resumir_ex", side_effect=resumir or (lambda s: ("resumo\n", True))), \
                mock.patch.object(P8, "escrever_atomico", side_effect=atomico), \
                mock.patch.object(P8.time, "sleep"), mock.patch.object(P8, "varrer_log", return_value=(dict.fromkeys(P8.CHAVES_LOG, 0), [], 0)), \
                mock.patch.object(P8.shutil, "copyfileobj"), mock.patch.object(P8.gzip, "open", mock.mock_open()), mock.patch("builtins.print"):
            open(dr.cl, "wb").write(b"x")
            dr.est["carga"] = dict(montada=True, bases=[dict(nome="A")])
            dr.fechar("tempo cumprido")
        return dr, ordem

    # ---- importante 1 (driver): JVM que nao saiu = nao copia, nao conta, sem snapshot em estado.json
    def test_jvm_viva_depois_do_stop_nao_copia_o_mundo_nem_grava_snapshot(self):
        dr, ordem = self.fecha(jvm_saiu=False)
        self.assertNotIn("guardar", ordem)                       # nada copiado com a JVM viva
        self.assertNotIn("COMPLETO", ordem)
        self.assertIsNone(dr.est["snapshot"])
        self.assertFalse(dr.est["snapshot_ok"])
        self.assertFalse(os.path.isdir(dr.saida + "/snap/world-test"))
        self.assertEqual(dr.est["bloco"]["estado"], "falhou")
        estado, info = B.classificar_pasta(dr.saida)
        self.assertEqual((estado, info["snapshot"]), ("falhou", None))      # o executor (velho ou novo) guarda snapshot None

    # ---- importante 1 (executor): bloco com falha aceito com snapshot SEM COMPLETO (pasta do driver antigo) nunca vira ponto de partida
    def test_falha_aceita_sem_snapshot_completo_nao_e_restaurada(self):
        ops = FakeOps([0.1 * H], ["sem-fechar", dict(estado="limpo", horas=3.0)])
        ex, A, snap1 = novo_executor(ops, alvo_h=10)
        ex.registrar_bloco_inicial()
        velho = tempfile.mkdtemp(prefix="p9velho-")
        mundo(velho + "/snap")                                   # como o driver antigo deixava: mundo copiado, sem COMPLETO
        b = dict(n=2, nome="bloco-02", pasta=velho, estado="falhou", base="bloco-01", horas=3.0, snapshot=velho + "/snap", aceito=True, de="x")
        ex.est["blocos"].append(b)
        ex.salvar()
        self.assertEqual(B.ultimo_bom(ex.est["blocos"])["nome"], "bloco-01")
        with mock.patch("builtins.print"):
            ex.iniciar_bloco()
        self.assertEqual(ops.restaurados, [snap1])
        # e o executor nao guarda snapshot sem COMPLETO de um bloco que acabou de fechar
        p3 = ex.est["blocos"][-1]["pasta"]
        fazer_bloco(p3, "falhou", 3.0, de="x")
        os.remove(p3 + "/snap/COMPLETO")
        with mock.patch("builtins.print"):
            ex.acompanhar(ex.est["blocos"][-1])
        self.assertIsNone(ex.est["blocos"][-1]["snapshot"])
        # um bloco limpo com COMPLETO continua servindo; o inicial (feito a mao, sem COMPLETO) tambem
        self.assertTrue(B.snapshot_de_partida(ex.est["blocos"][0]))

    def test_restauro_confere_o_completo_de_novo_antes_de_apagar_o_mundo(self):
        ops = FakeOps([0.1 * H], [])
        ex, A, snap1 = novo_executor(ops, alvo_h=10)
        ex.registrar_bloco_inicial()
        with mock.patch.object(B, "ultimo_bom", return_value=dict(nome="bloco-02", pasta="p", snapshot=snap1)), mock.patch("builtins.print"):
            with self.assertRaises(B.ErroExecutor):
                ex.iniciar_bloco()
        self.assertEqual(ops.restaurados, [])

    # ---- importante 2: sync depois que a JVM saiu e antes de copiar; e de novo depois da copia e antes do COMPLETO
    def test_sync_antes_da_copia_e_antes_do_completo(self):
        dr, ordem = self.fecha()
        self.assertEqual(ordem, ["sync", "sync", "guardar", "sync", "COMPLETO"])  # 1o sync: antes do marcador jvm_saiu_apos_stop
        self.assertTrue(os.path.isfile(dr.saida + "/snap/COMPLETO"))

    # ---- menor A: corte dentro do terminar() (fase 'fim' gravada, resultado do bloco nao): o driver relancado completa, nao recusa
    def test_corte_no_terminar_e_completado_pelo_driver_relancado(self):
        class Corte(BaseException):
            pass

        def morre(s):
            raise Corte()
        with self.assertRaises(Corte):
            self.fecha(resumir=morre)
        saida = self.dr.saida
        est = json.load(open(saida + "/estado.json"))
        self.assertEqual((est["fase"], est["bloco"]["estado"]), ("fim", "preparando"))
        self.assertEqual(B.classificar_pasta(saida)[0], "incompleto")
        t_fechou = est["t_fechou"]
        with mock.patch.object(P8, "resumir_ex", return_value=("resumo\n", True)), mock.patch("builtins.print"):
            rc = P8.main([saida])
        self.assertEqual(rc, 0)
        estado, info = B.classificar_pasta(saida)
        self.assertEqual((estado, info["horas"], info["snapshot"]), ("limpo", 3.0, saida + "/snap"))
        self.assertEqual(json.load(open(saida + "/estado.json"))["t_fechou"], t_fechou)
        # um 'fim' com o resultado do bloco ja gravado continua recusado
        with self.assertRaises(SystemExit):
            P8.main([saida])


BLOCO5 = os.environ.get("HOSHIE_BLOCO5", "/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad/degrauB/p9/blocos-24h/bloco-05/periodos")


def heaps_do_arquivo(caminho):
    txt = open(caminho).read()
    antes = txt.split("--- heap_info antes")[1].split("--- heap_info depois")[0]
    return antes, txt.split("--- heap_info depois")[1]


class TesteMenoresDaFerramentaDeBlocos(unittest.TestCase):
    """Degrau C, passo 2: menores do relatorio do B (6.5 item 3): trava por copia, .bash sem conferir arranque, progresso.txt que volta no
    tempo, teste da leitura de heap que pulava sem os arquivos do bloco 5, agregador que nao contava leituras invalidas."""

    def test_heap_bom_e_ruim_sem_depender_dos_arquivos_do_bloco_5(self):
        h = lambda n: "  region size 16384K, %d young (%dK), 2 survivors (32768K)\n" % (n, n * 16384)
        self.assertEqual((P8.ler_regioes_jovens(h(24)), P8.ler_regioes_jovens(h(6))), (24, 6))
        self.assertTrue(P8.avaliar_leitura_heap(h(24), h(6))[0])                  # os mesmos numeros do memoria-05 real
        ok, motivo = P8.avaliar_leitura_heap(h(177), h(184))                      # e do memoria-06 real (GC pulado)
        self.assertFalse(ok)
        self.assertIn("nao cairam", motivo)
        ok, motivo = P8.avaliar_leitura_heap(h(24), h(6), linhas_puladas=1)
        self.assertFalse(ok)
        self.assertIn("pre-dump GC was skipped", motivo)

    def test_agregador_conta_as_leituras_invalidas(self):
        mem = lambda v, ok: dict(vivos_bytes=v * 2 ** 20, **({} if ok is None else dict(valida=ok)))
        serie = [dict(decorrido_s=i * 1800, memoria=mem(v, ok)) for i, (v, ok) in enumerate([(1500, None), (1510, True), (4426, False), (4430, False)])]
        self.assertEqual(B.heap_invalidos(serie), 2)
        self.assertEqual(B.heap_invalidos([dict(decorrido_s=0, memoria=mem(1500, None)), dict(decorrido_s=1, memoria={})]), 0)
        sl, n = B.inclinacao_do_heap(serie)
        self.assertEqual(n, 2)

    def test_progresso_nao_volta_no_tempo(self):
        d = tempfile.mkdtemp(prefix="p9prog-")
        c = d + "/progresso.txt"
        self.assertTrue(B.hora_do_progresso_mais_nova(c, "hora: 2026-12-06 10:00:00"))          # arquivo ainda nao existe
        open(c, "w").write("hora: 2026-12-06 10:00:00\nresto\n")
        self.assertTrue(B.hora_do_progresso_mais_nova(c, "hora: 2026-12-06 10:00:00"))          # igual: grava
        self.assertTrue(B.hora_do_progresso_mais_nova(c, "hora: 2026-12-06 10:00:01"))
        self.assertFalse(B.hora_do_progresso_mais_nova(c, "hora: 2026-12-06 09:59:59"))         # mais velha: nao grava
        open(c, "w").write("lixo\n")
        self.assertTrue(B.hora_do_progresso_mais_nova(c, "hora: 2026-12-06 09:59:59"))          # ilegivel: nao trava o progresso para sempre

    def test_trava_por_copia(self):
        d = tempfile.mkdtemp(prefix="p9trava-")
        os.makedirs(d + "/copia")
        a = B.trava_da_copia(d + "/copia")
        self.assertIsNotNone(a)
        import subprocess
        r = subprocess.run([sys.executable, "-c", "import sys; sys.path.insert(0, %r); import p9_blocos as B; sys.exit(0 if B.trava_da_copia(%r) is None else 3)" % (
            os.path.dirname(os.path.abspath(__file__)), d + "/copia")], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        self.assertEqual(r.returncode, 0, r.stdout)              # outro processo NAO consegue a trava enquanto esta a segura
        a.close()
        r = subprocess.run([sys.executable, "-c", "import sys; sys.path.insert(0, %r); import p9_blocos as B; sys.exit(0 if B.trava_da_copia(%r) is not None else 3)" % (
            os.path.dirname(os.path.abspath(__file__)), d + "/copia")], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        self.assertEqual(r.returncode, 0, r.stdout)              # solta ao fechar
        self.assertFalse(os.path.exists(d + "/copia/executor.lock"))        # a trava fica ao lado da copia, nao dentro

    def test_bash_com_executor_que_morre_logo_nao_diz_iniciado(self):
        import subprocess
        d = tempfile.mkdtemp(prefix="p9bash-")
        aqui = os.path.dirname(os.path.abspath(__file__))
        r = subprocess.run(["bash", aqui + "/p9_blocos.bash", d + "/raiz", "--argumento-que-nao-existe"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                           universal_newlines=True, timeout=60)
        self.assertEqual(r.returncode, 2, r.stdout)
        self.assertIn("nao ficou de pe", r.stdout)
        self.assertNotIn("executor iniciado", r.stdout)


@unittest.skipUnless(os.path.isdir(BLOCO5), "sem os heap_info reais do bloco 5")
class TesteLeituraDeHeapInvalida(unittest.TestCase):
    """Hoshiestar: GC locker preso pula o GC do histograma ('pre-dump GC was skipped'); o ponto fica invalido e fora do criterio de vazamento."""

    def test_heap_info_real_bom_e_ruim(self):
        a, d = heaps_do_arquivo(BLOCO5 + "/memoria-05.txt")
        self.assertEqual((P8.ler_regioes_jovens(a), P8.ler_regioes_jovens(d)), (24, 6))
        self.assertTrue(P8.avaliar_leitura_heap(a, d)[0])
        a, d = heaps_do_arquivo(BLOCO5 + "/memoria-06.txt")
        self.assertEqual((P8.ler_regioes_jovens(a), P8.ler_regioes_jovens(d)), (177, 184))
        ok, motivo = P8.avaliar_leitura_heap(a, d)
        self.assertFalse(ok)
        self.assertIn("nao cairam", motivo)

    def test_linha_do_console_invalida_mesmo_com_jovens_boas(self):
        a, d = heaps_do_arquivo(BLOCO5 + "/memoria-05.txt")
        ok, motivo = P8.avaliar_leitura_heap(a, d, linhas_puladas=1)
        self.assertFalse(ok)
        self.assertIn("pre-dump GC was skipped", motivo)

    def test_limites_e_heap_ilegivel(self):
        h = lambda n: "  region size 16384K, %d young (%dK), 2 survivors (32768K)" % (n, n * 16384)
        self.assertTrue(P8.avaliar_leitura_heap(h(100), h(32))[0])       # no limite
        self.assertTrue(P8.avaliar_leitura_heap(h(200), h(100))[0])      # queda de 50%
        self.assertFalse(P8.avaliar_leitura_heap(h(200), h(101))[0])
        self.assertTrue(P8.avaliar_leitura_heap(h(10), h(12))[0])        # ja era pequeno
        self.assertFalse(P8.avaliar_leitura_heap("", "")[0])

    def test_contar_linhas_do_console(self):
        c = tempfile.mkdtemp(prefix="cl-") + "/console.log"
        open(c, "w").write("a\n[warning][gc] GC locker is held; pre-dump GC was skipped\n")
        n, pos = P8.contar_linhas_arquivo(c, P8.PULOU_GC)
        self.assertEqual(n, 1)
        open(c, "a").write("b\n[warning][gc] GC locker is held; pre-dump GC was skipped\n")
        self.assertEqual(P8.contar_linhas_arquivo(c, P8.PULOU_GC, pos)[0], 1)
        self.assertEqual(P8.contar_linhas_arquivo(c + "x", P8.PULOU_GC, 5), (0, 5))

    def _driver(self, h_ruim_ate):
        """Driver de mentira: jcmd devolve o heap_info bom/ruim do bloco 5; as `h_ruim_ate` primeiras tentativas sao ruins."""
        ruim, bom = heaps_do_arquivo(BLOCO5 + "/memoria-06.txt"), heaps_do_arquivo(BLOCO5 + "/memoria-05.txt")
        d = tempfile.mkdtemp(prefix="p9mem-")
        os.makedirs(d + "/periodos")
        dr = P8.Driver.__new__(P8.Driver)
        dr.saida, dr.cl, dr.espera_histograma_s = d, d + "/console.log", 0
        dr.pid = lambda: 123
        dr.alertas = []
        dr.alerta = dr.alertas.append
        dumps = []
        dr.thread_dump = lambda k, rotulo="periodo", pasta="dumps": dumps.append((rotulo, pasta))
        est = dict(n=0, fase=None)
        hist = "   1:  10  1000 java.lang.String\nTotal 10 1000\n"

        def jcmd(pid, *args, timeout=0):
            if args[0] == "GC.class_histogram":
                est["n"] += 1
                return 0, hist
            est["h"] = est.get("h", -1) + 1      # chamadas de heap_info: par (antes, depois) = h // 2
            par = ruim if est["h"] // 2 < h_ruim_ate else bom
            return 0, "garbage-first heap   total 8388608K, used 1K [0x0, 0x1)\n" + par[est["h"] % 2]
        return dr, dumps, jcmd

    def test_memoria_repete_ate_ficar_valida(self):
        dr, dumps, jcmd = self._driver(2)
        with mock.patch.object(P8, "jcmd", jcmd):
            out = dr.memoria(7)
        self.assertEqual((out["valida"], out["tentativas"]), (True, 3))
        self.assertEqual([x[1] for x in dumps], ["periodos", "periodos"])
        self.assertIn("tentativa 1", out["motivo_validade"])
        self.assertEqual(dr.alertas, [])

    def test_memoria_tres_tentativas_ruins(self):
        dr, dumps, jcmd = self._driver(99)
        with mock.patch.object(P8, "jcmd", jcmd):
            out = dr.memoria(7)
        self.assertEqual((out["valida"], out["tentativas"]), (False, 3))
        self.assertEqual(len(dumps), 2)
        self.assertEqual(len(dr.alertas), 1)

    def test_memoria_linha_do_console_durante_a_leitura(self):
        dr, dumps, jcmd = self._driver(0)
        n = {"i": 0}

        def jcmd2(pid, *a, **k):
            if a[0] == "GC.class_histogram" and n["i"] == 0:
                n["i"] = 1
                open(dr.cl, "a").write("[warning][gc] GC locker is held; pre-dump GC was skipped\n")
            return jcmd(pid, *a, **k)
        with mock.patch.object(P8, "jcmd", jcmd2):
            out = dr.memoria(7)
        self.assertEqual((out["valida"], out["tentativas"]), (True, 2))

    def test_criterio_ignora_pontos_invalidos(self):
        def serie(vals):
            return [dict(rotulo="p%d" % i, decorrido_s=i * 1800, memoria=dict(vivos_bytes=v * 2 ** 20, **({} if ok is None else dict(valida=ok))),
                         disco=dict(console_log=1, mundo=1, logs_copia=1, jfr=1, saida=1, livre_gib=10), estado={}, fotos_invariantes=dict(descontadas=0))
                    for i, (v, ok) in enumerate(vals)]
        base = [(1500, None), (1500, True), (1520, True), (1510, True)]
        s = serie(base + [(4426, False)])
        self.assertEqual(len([p for p in s if P8.ponto_heap_valido(p)]), 4)
        self.assertEqual(B.inclinacao_do_heap(s)[1], 4)
        # criterio de ponta a ponta no resumir
        self.assertIn("PASSOU", self._linha_vazamento(s))
        self.assertIn("1 ponto(s) INVALIDO(S) ignorado(s)", self._linha_vazamento(s))
        s2 = serie([(1500, True), (4426, False), (4430, False)])
        ln = self._linha_vazamento(s2)
        self.assertIn("INFORMATIVO", ln)
        self.assertIn("2 ponto(s) INVALIDO(S)", ln)
        self.assertNotIn("FALHOU", ln)

    def _linha_vazamento(self, serie):
        d = tempfile.mkdtemp(prefix="p9res-")
        os.makedirs(d + "/fotos")
        P = dict(modo="paralelo", threads=3, duracao_s=3600, religar=False, carga=dict(ligada=False, bases=2, kits=2))
        json.dump(dict(params=P, fase="fim", jar_sha="x", motivo_fim="tempo cumprido", falhas=[], alertas=[], acum={}, jvm_saiu_apos_stop=True), open(d + "/estado.json", "w"))
        open(d + "/series.jsonl", "w").write("\n".join(json.dumps(x) for x in serie) + "\n")
        open(d + "/fotos/fotos.jsonl", "w").write("")
        txt = P8.resumir(d)
        return next(l for l in txt.splitlines() if l.startswith("sem vazamento (heap vivo)"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
