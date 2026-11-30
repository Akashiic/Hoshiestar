import re,collections,sys,glob
RX=re.compile(r"\s+\[(so-X-Y|baseline|-)\]\s+(\w+)\s+\((-?\d+), (-?\d+), (-?\d+)\)\s*(.*)")
def ler(f):
    d=[]
    for l in open(f):
        m=RX.match(l)
        if m: d.append((m.group(1),m.group(2),(int(m.group(3)),int(m.group(4)),int(m.group(5))),m.group(6)))
    return d
ruidos=["ruido-N1xN1b","ruido-N1xN2","ruido-A1xA2","ruido-A1xA2b","ruido-A2xA2b"]
univ_pos=collections.defaultdict(set); univ_ch=set()
for r in ruidos:
    for tag,tipo,p,res in ler(r+".txt"):
        univ_pos[tipo].add(p); univ_ch.add((p[0]>>4,p[2]>>4))
print("universo de ruido (execucoes iguais):",{k:len(v) for k,v in univ_pos.items()},"chunks",len(univ_ch))
for f in ("N1xA1_base-N2","A1xN1_base-A2","N1bxA2b_base-N2","A2bxN1b_base-A1","N2xA1_base-N1b"):
    d=ler(f+".txt")
    sx=[x for x in d if x[0]=="so-X-Y"]
    por_tipo=collections.Counter(x[1] for x in sx)
    fora_pos=[x for x in sx if x[2] not in univ_pos[x[1]]]
    fora_ch=[x for x in sx if (x[2][0]>>4,x[2][2]>>4) not in univ_ch]
    print("%-18s total %d so-X-Y %d %s | fora das posicoes de ruido: %d | fora das chunks de ruido: %d"%(f,len(d),len(sx),dict(por_tipo),len(fora_pos),len(fora_ch)))
    for x in fora_ch[:5]: print("      CHUNK FORA:",x)
