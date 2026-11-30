#!/bin/bash
P=/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad/degrauB/p9; O=$P/t6/dif; R=/home/user/Hoshiestar/tools; Q=$P/t6/cmp
c() { nome=$1; X=$2; Y=$3; Z=$4
  if [ -n "$Z" ]; then nice -n 19 python3 -I $R/mundo_comparar.py mca $O/$X/snap-tstar $O/$Y/snap-tstar --baseline $O/$Z/snap-tstar --saida $Q/$nome.txt > $Q/$nome.resumo 2>&1
  else nice -n 19 python3 -I $R/mundo_comparar.py mca $O/$X/snap-tstar $O/$Y/snap-tstar --saida $Q/$nome.txt > $Q/$nome.resumo 2>&1; fi
  echo "$nome: $(grep -m1 'diferencas' $Q/$nome.resumo)" >> $Q/tabela2.txt
}
: > $Q/tabela2.txt
c ruido-N1xN1b N1 N1b
c ruido-N1xN2 N1 N2
c ruido-A1xA2b A1 A2b
c ruido-A2xA2b A2 A2b
c N1bxA2b_base-N2 N1b A2b N2
c A2bxN1b_base-A1 A2b N1b A1
c N2xA1_base-N1b N2 A1 N1b
echo FIM >> $Q/tabela2.txt
