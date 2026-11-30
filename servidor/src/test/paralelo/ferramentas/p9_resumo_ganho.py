import json,glob,os,re
P=os.path.dirname(os.path.abspath(__file__))
for f in sorted(glob.glob(P+"/ganho-*.json")):
    d=json.load(open(f))
    print("== %s (cenario %s) jar %s mundo %s java %s valido %s parada_limpa %s crash %s"%(d["rotulo"],d["cenario"],d["jar_sha"][:8],d["mundo_base"],(d.get("java_linha") or "")[8:60],d.get("boot_valido"),d.get("parada_limpa"),d.get("crash_reports")))
    b=d.get("base",{}); print("   base: elegiveis %s de %s com tile; tiles fase %s de %s; modo %s; visao_jogo %s bots %s/%s"%(b.get("elegiveis"),b.get("com_tile"),b.get("tiles_fase"),b.get("tiles_validos"),b.get("modo"),d.get("visao_no_jogo"),d.get("bots_entraram"),d.get("bots_nos_sitios")))
    for w in d["janelas"]:
        fs=w.get("fase")
        print("   %-12s overall %.2f dim0 %.2f ms | fase %s | elegiveis %s tiles_fase %s | espera_confere %s %s"%(w["rotulo"],w["mediana_overall"] or -1,w["mediana_dim0"] or -1,("%.2f ms (lotes %.2f, %d ticks)"%(fs["fase_ms"],fs["lotes_ms"],fs["ticks"])) if fs else "-",w.get("elegiveis"),w.get("tiles_fase"),w["espera_confere"],w["regioes_com_espera"]))
        c=w.get("csv_por_regiao") or {}
        for rid,v in sorted(c.items(),key=lambda kv:-kv[1]["mediana"])[:6]:
            print("        csv %-12s n=%d med %.2f p95 %.2f max %.1f"%(v["nome"],v["n"],v["mediana"],v["p95"],v["maximo"]))
        if w.get("jfr_resumo"):
            print("        JFR:", " | ".join(l.strip() for l in w["jfr_resumo"].splitlines() if "amostras" in l or "algum quadro" in l))
    fin=d.get("final")
    if fin: print("   final:",{k:v for k,v in fin.items() if v not in (0,None) or k in ("guardas_ilegal","invariantes","falhas","emergencias")})
