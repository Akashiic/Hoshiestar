# Teste 8, bloco 5: o salto do heap vivo de ~1,56 GiB para 4426 MiB na leitura final

Lente pedida: rede e bots (hipótese: pacotes de saída do Netty acumulados numa conexão que parou de ler).
Tema: medição de memória. Não envolve perda nem duplicação de item, energia ou bloco (livro-caixa, itens e tiles conferidos iguais em todas as fotos, `resumo.txt`).

## Resumo (5 linhas)
1. O salto é **erro de medição**, não vazamento: na leitura final o `GC.class_histogram` **não fez o GC completo** e contou lixo junto com o que está vivo (verificado).
2. A JVM escreveu no console, às 18:43:31 UTC, `[warning][gc] GC locker is held; pre-dump GC was skipped` (a única ocorrência nos blocos 2 a 5).
3. O JFR confirma: as 7 operações `GC_HeapInspection` do bloco aparecem; as 6 primeiras têm um `G1Full "Heap Inspection Initiated GC"` no mesmo instante; a final (18:43:32 UTC) não tem nenhum GC.
4. O heap depois de cada GC jovem ficou de 1581 a 1626 MiB nos últimos 30 min, o mesmo serrote dos 30 min anteriores (1611 a 1626 MiB); não há subida real. A hipótese do Netty cai.
5. Recomendação: a ferramenta deve tratar "GC pulado" como leitura inválida e repetir; o bloco 5 não deve contar como vazamento.

## Evidência

### E1. Como a ferramenta mede (verificado)
- `p8_24h.py:982-990` (em `.../fork/Crucible/src/test/paralelo/ferramentas/`): `GC.heap_info` antes, `GC.class_histogram` (comentário: "GC completo: so conta o que esta vivo"), `GC.heap_info` depois. "vivos" = total do histograma.
- A memória é lida dentro da gravação JFR: `periodo()` chama `self.memoria(k)` e só depois `self.jfr_fim()` (`p8_24h.py:1096-1103`). Por isso a leitura final aparece no JFR.

### E2. A leitura final não teve GC completo (verificado)
- `periodos/memoria-05.txt` (18:12): heap usado antes 2016867K, depois 1696271K, **6 regiões jovens** depois. Histograma 1636 MB. O GC aconteceu.
- `periodos/memoria-06.txt` (final): heap usado antes 4524558K (177 regiões jovens), depois 4630771K (**184 regiões jovens**, cerca de 2,9 GiB). Depois de um GC completo do G1 não sobram regiões jovens; o heap não caiu, subiu. Logo não houve GC completo.
- `periodo-final.json`: `histograma_s` 2,9; `heap_usado_antes_kb` 4524558; `heap_usado_depois_kb` 4630771.

### E3. A JVM avisou que pulou o GC (verificado)
- `console-principal.log.gz` do bloco 5, linha 183941 (também em `.../p8/copia/console.log:183941`, só lido): `[11405.203s][warning][gc] GC locker is held; pre-dump GC was skipped`, entre linhas com hora 15:43:31 e 15:43:35 (hora local do console, UTC-3 = 18:43:31 a 18:43:35 UTC).
- `zgrep -c "pre-dump"` nos `console-principal.log.gz`: bloco 02 = 0, 03 = 0, 04 = 0, 05 = 1.
- Código do JDK 21 (`src/hotspot/share/gc/shared/gcVMOperations.cpp`, https://raw.githubusercontent.com/openjdk/jdk21u/master/src/hotspot/share/gc/shared/gcVMOperations.cpp): `VM_GC_HeapInspection::collect()` retorna `false` sem coletar se `GCLocker::is_active()`; `doit()` então emite esse aviso e faz o histograma assim mesmo, contando objetos mortos. "GC locker" é a trava que a JVM segura enquanto alguma thread está numa região crítica JNI (código nativo acessando um array Java direto); enquanto ela está ativa, o GC não pode mover objetos.
- O mesmo JFR mostra 4 `GCLocker Initiated GC` ao longo do bloco (`jfr print --events jdk.GarbageCollection`, ex.: 12:59:48, 13:31:28, 13:34:25, 14:17:29 em hora local), ou seja, regiões críticas JNI acontecem nesse servidor; cair numa delas na hora do histograma é questão de sorte.

### E4. JFR: as 7 inspeções de heap e os GCs (verificado)
Comando: `jfr print --events jdk.ExecuteVMOperation` e `jdk.GarbageCollection` em `jfr/p8-final.jfr` (horas impressas em UTC-3; somar 3 h).
| Inspeção (`GC_HeapInspection`, caller "Attach Listener") | GC completo no mesmo instante |
|---|---|
| 15:43:31 UTC (t0) | G1Full "Heap Inspection Initiated GC", 797 ms |
| 16:13:39 | G1Full, 754 ms |
| 16:43:31 | G1Full, 781 ms |
| 17:13:35 | G1Full, 760 ms |
| 17:43:48 | G1Full, 903 ms |
| 18:13:38 | G1Full, 877 ms |
| **18:43:32 (final)** | **nenhum** (último GC do arquivo: G1New às 18:42:52) |

### E5. O heap real não subiu (verificado; derruba a hipótese do Netty)
`jfr print --json --events jdk.GCHeapSummary`, campo `heapUsed` com `when = "After GC"` (horas em UTC):
- 18:05 a 18:13 (antes da leitura m150): 1611 → 1626 MiB; GC completo da m150 às 18:13:38: 1560 MiB.
- 18:14:38 a 18:42:52: 1581 → 1626 MiB, crescendo ~1-2 MiB por GC jovem e voltando no GC completo seguinte; mesmo padrão das janelas anteriores (GCs jovens entre ~1585 e ~1626 MiB).
- Leituras 'After GC' de ~1780-1910 MiB existem até 17:47 UTC, mas todas pertencem a ciclos `G1Old` (ciclo concorrente), gravadas ~3 s depois do início do ciclo, com alocação nova incluída (casado por `gcId`: ex. gcId 194, G1Old 17:26:17, 1882 MiB; gcId 214, G1Old 17:41:02, 1800 MiB). Não são GC jovem nem completo; não indicam subida.
- Último GC jovem antes da leitura final, 18:42:52: antes 5690 MiB, depois 1626 MiB. A taxa de alocação é de ~4 GiB por ~58 s (intervalo entre GCs jovens), o que basta para encher os ~2,9 GiB de jovem vistos 40 s depois.
- Conta que fecha (verificado com os números acima): ~4064 MiB liberados por GC jovem a cada ~58 s = ~70 MiB/s de alocação; de 18:42:52,7 a 18:43:32,4 são ~40 s, ou seja ~2,8 GiB de jovem novo; 1626 MiB + ~2,8 GiB ≈ 4,4 GiB, contra 4418 MiB no `heap_info antes` e 4426 MiB no histograma. O 'salto' é exatamente um enchimento normal do jovem, sem resíduo.
- Conferência de hora do aviso: uptime 11405,2 s; 18:43:32 menos 11405 s dá início da JVM ~15:33:27 UTC, igual ao 'DRIVER NOVO' 15:33:26 do `progresso.log` (o processo foi lançado nesse minuto). O aviso pertence à leitura final.
- Conclusão: o vivo era no máximo 1626 MiB às 18:42:52 e o histograma das 18:43:32 contou ~2,8 GiB de lixo jovem.

### E6. Por que as classes do "final" parecem rede e eventos (inferência, parcialmente verificada)
- As classes que "apareceram" (`UnpooledHeapByteBuf`, `HeapByteBuffer`, `DefaultChannelPromise`, `[B`, `EntityEvent$CanUpdate`, `ChunkCoordIntPair`, `Long`, `StackFrameInfo`, `MemberName`) são de objetos de vida curta que o servidor aloca o tempo todo (pacotes de chunk para os andarilhos, eventos Forge por entidade por tick, etc.). Num histograma sem GC elas aparecem na proporção da alocação recente, não do que está preso. Coerente com E5, mas a origem de cada classe não foi rastreada.

### E7. Bots e rede no fim do bloco (verificado)
- Todos os bots encerraram às 18:43:38 com `erros: []` (`bots/*.log`, última linha de cada).
- Andarilho2, o que mais recebe chunks, seguiu recebendo até o fim: 63732 chunks às 18:13:12 → 76328 às 18:43:16, passo constante (~1570 a cada ~3m45s) (`bots/Andarilho2.log`). Não parou de ler.
- O padrão dos bots é igual ao do bloco 4 (Andarilho2.log com 740 linhas nos dois; Andarilho1/3/4 com ~105-115 mil linhas nos dois).
- fds estáveis 1110 → 1111 e threads 337 → 340 (`progresso.log`, períodos m150 e final): nenhuma conexão nova ou presa.

### E8. Bloco 4 (comparação, verificado)
- `bloco-04/progresso.log`: vivos 1576, 1577, 1578 MiB nas três últimas leituras (incluindo a final); `zgrep -c "pre-dump"` = 0. A mesma medição, com o GC feito, dá o mesmo patamar do bloco 5.

## Recomendação
- Não tratar o bloco 5 como vazamento. Para o critério, o "vivo" final real é ~1,6 GiB (último GC jovem 1626 MiB; GC completo anterior 1560 MiB).
- Corrigir a ferramenta (não é código do servidor): depois do `GC.class_histogram`, considerar a leitura inválida se o `heap_info` depois não caiu ou mostra muitas regiões jovens, ou se o console ganhou a linha `pre-dump GC was skipped`; nesse caso esperar alguns segundos e repetir (até N vezes). Alternativa mais robusta: usar o valor `After GC` do GC completo no JFR, ou `GC.run` seguido de `GC.heap_info` (atenção: com `-XX:+DisableExplicitGC` o `GC.run` não coleta; o comentário em `p8_24h.py:21` diz que o histograma foi escolhido por isso).
- Decisão do coordenador: refazer só a leitura (não dá mais, a JVM já parou) ou aceitar o bloco 5 com base em E5 e retomar o encadeamento. A evidência do JFR basta para a segunda opção, na minha leitura.

## O que não foi verificado
- O vivo exato às 18:43:32 nunca foi medido: não houve GC nenhum entre 18:42:52 e o JFR.stop (18:43:37). O que está verificado é 'no máximo 1626 MiB às 18:42:52' mais uma leitura final inválida.
- Qual thread segurava o GC locker às 18:43:32 (nenhum thread dump nesse instante; o `threads-periodo-06` foi tirado depois). Hipótese: compressão zlib de pacotes de chunk (Deflater usa região crítica JNI) ou E/S de arquivo; não confirmada.
- A origem de cada classe do histograma final (E6) não foi rastreada no JFR (`jdk.ObjectAllocationSample` com pilha); só a conclusão agregada (heap depois do GC estável) está verificada.
- Não foi aberto `jdk.OldObjectSample` (52 eventos) para procurar vazamento lento; com o heap depois do GC estável nos 3 h, não foi prioridade.
- A frequência com que o GC locker pula o GC nesse servidor (1 em 7 leituras neste bloco, 0 nos blocos 2-4; os blocos anteriores ao 2 não foram olhados).
