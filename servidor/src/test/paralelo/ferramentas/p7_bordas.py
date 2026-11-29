# Cenario 'bordas' do p7_boot.py (executado dentro dele com exec; usa os nomes dele). Teste 3 da secao 12, parte "bordas":
# andarilhos entre os sitios (regioes juntando e separando), baus quebrados e repostos em serie, uma regiao entrando e
# saindo de corte, 'injetar quebrar' num tile ja despachado; no fim 'stop' com a fase rodando.
duracao = (a.minutos or 15) * 60
walk = andarilhos(6, velocidade=40, tamanho=2000)
d_ant = d0
amostras = []   # (hora, elegiveis, com_tile, lotes)
t_ini = time.time()
quebrou = 0
corte_feito = False
corte_fim = False
r.log("bordas: %d s com 8 bots parados e 6 andarilhos" % duracao)
k = 0
while time.time() - t_ini < duracao:
    k += 1
    quebra_e_repoe(k % 7)
    dec = time.time() - t_ini
    if k % 6 == 0:
        t, d = L.estado(copia, 3)
        amostras.append((time.strftime("%H:%M:%S"), d.get("elegiveis"), d.get("com_tile"), d.get("lotes"), d.get("guardas_ilegal"), d.get("delegados")))
        print("    [%s] elegiveis %s de %s lotes %s guardas_ilegal %s delegados %s sujos %s serie_juncao %s" % (
            amostras[-1][0], d.get("elegiveis"), d.get("com_tile"), d.get("lotes"), d.get("guardas_ilegal"), d.get("delegados"), d.get("sujos_fase"), d.get("serie_juncao")), flush=True)
    if dec > duracao * 0.35 and not corte_feito:
        corte_feito = True
        n = r.tamanho(cl)
        r.cmd(copia, "hoshie regioes modo cortar")
        r.cmd(copia, "hoshie regioes teste %d %d 80" % (sites.SITIOS[0][1], sites.SITIOS[0][2]))
        time.sleep(3)
        r.log("corte: modo cortar e espera de teste de 80 ms na regiao do SitioA")
        for l in L.lido_desde(cl, n).splitlines():
            if "regioes" in l.lower() or "teste" in l.lower() or "modo" in l.lower():
                print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:260], flush=True)
    if corte_feito and not corte_fim and dec > duracao * 0.35 + 120:
        corte_fim = True
        n = r.tamanho(cl)
        r.cmd(copia, "hoshie regioes teste %d %d 0" % (sites.SITIOS[0][1], sites.SITIOS[0][2]))
        r.cmd(copia, "hoshie regioes modo medir")
        time.sleep(3)
        r.log("corte: espera de teste tirada e modo medir de volta")
        r.cmd(copia, "hoshie regioes")
        time.sleep(4)
        for l in L.lido_desde(cl, n).splitlines():
            if "cort" in l.lower() or "regioes" in l.lower():
                print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:300], flush=True)
    if dec > duracao * 0.75 and quebrou < 2 and (k % 12 == 0):
        i, nome, ox, oz = sites.todas()[(quebrou * 5 + 1) % len(sites.todas())]
        n = r.tamanho(cl)
        r.cmd(copia, "hoshie paralelo injetar quebrar %d 4 %d" % (ox + 1, oz + 1))
        quebrou += 1
        time.sleep(6)
        for l in L.lido_desde(cl, n).splitlines():
            if "quebrar" in l.lower() or "reconferencia" in l.lower():
                print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:260], flush=True)
    time.sleep(10)
t, d = estado_curto("final das bordas")
el = [x[1] for x in amostras if x[1] is not None]
r.log("RESUMO bordas: amostras %d; regioes elegiveis min %s max %s; lotes por tick min %s max %s; injetar quebrar x%d; zeros %s" % (
    len(amostras), min(el) if el else None, max(el) if el else None,
    min(x[3] for x in amostras if x[3] is not None) if amostras else None, max(x[3] for x in amostras if x[3] is not None) if amostras else None, quebrou, zeros(d)))
r.cmd(copia, "hoshie paralelo injetar dormir 8000")
r.esperar_texto(cl, "dorme 8000 ms", desde=r.tamanho(cl) - 200, limite=30, passo=0.5)
r.cmd(copia, "stop")
r.log("'stop' com a fase rodando e 14 bots online")
walk.sair()
fim(True)
