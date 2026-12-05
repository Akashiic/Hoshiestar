# Pendência 22g: duas threads de região rodando código de tile ao mesmo tempo? (JFR do teste 8)

Investigador, 2026-12-02. Só leitura dos JFR e do código; nenhum servidor ligado. Tema ligado a risco de item (concorrência entre tiles), por isso cada número abaixo traz fonte.

## Resumo (5 linhas)

1. Em 7 blocos limpos do teste 8 (17,98 h de JFR, 1189 amostras das threads "Hoshiestar Regiao #1..#3"), **nenhuma** vez duas threads de região apareceram em código de tile na mesma passada do amostrador: 0 pares tile+tile; 0 de 4 pares com as duas threads dentro de `Trabalhador.rodarLote` (verificado).
2. Esse zero **não é informativo por construção**: o trabalho Java de um lote dura ~3 µs (estimativa), e o amostrador do JFR suspende uma thread por vez, com ~250 µs (mediana) entre duas amostras da mesma passada; o JFR desta carga não tem resolução para ver tile+tile, nem se acontecesse (verificado: número; inferência: conclusão).
3. Os contadores do jogo dão um teto: no máximo 19 a 20% das fases tiveram uma segunda thread pegando lote (`threads acordadas` / fases com lote = 1,18 a 1,20); isso não prova sobreposição no tempo. Nos 4 pares de mesma passada, uma thread estava no lote e a outra ainda em `Barreira.esperarFase:590` (acordando ou voltando a estacionar).
4. Tempo: cada thread de região fica estacionada em `esperarFase` (esperas de 20 ms ou mais) 99,8% do tempo do JFR; das amostras em código Java, 18,5% têm tile na pilha, 58% são contabilidade do lote, 16% acordar/estacionar.
5. **A 22g continua aberta**: o teste 8 não demonstra execução simultânea de código de tile. Fechar exige outro tipo de prova (opções no fim; decisão do coordenador).

## Fontes e ferramentas

- JFR: `p8-final.jfr` de `blocos-24h/bloco-{02,03,04,06,09,13}/jfr/`; bloco 1: o `teste8-24h-b/jfr/p8-final.jfr` tem **0 bytes** (`ls -la`, verificado), usei `p8-parcial-02.jfr` (14483 s). Os `p8-parcial-05.jfr` dos outros blocos não foram somados (o final cobre o bloco: bloco-04 começa 11:30:12, igual ao início do bloco em `bloco-04/resumo.txt:3`).
- Ferramenta: `/usr/lib/jvm/java-21-openjdk-amd64/bin/jfr` (só para `summary`) e três programas Java com `jdk.jfr.consumer.RecordingFile`, no scratchpad: `/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad/p22g/Analisa.java` (contagens, janelas, espera, CPU), `Pares.java` (pilha completa de cada par de threads de região a menos de 20 ms), `Passo.java` (espaçamento dentro da passada e flags). Saídas: `an-bloco-*.txt`, `pares-*.txt` na mesma pasta.
- Nome real das threads: `"Hoshiestar Regiao #i"` (`Paralelo.java:32`, `ThreadRegiao.java:15`); confirmado no JFR (`explora-b04.txt`).
- Quadro de tile: método `func_145845_h` (nome SRG de `updateEntity` em 1.7.10) ou `updateEntity` em qualquer ponto da pilha, ou topo em `TileEntityChest/EnderChest/EnchantmentTable` (onda 1 = mesa, baú, baú de ender; decisão 38a, `PROGRESSO.md:127`). No JFR aparecem só `TileEntityChest`, `TileEntityEnderChest` e `TileEntityEnchantmentTable.func_145845_h` (verificado).

## Evidência

### 1. Configuração do JFR (verificado, `jdk.ActiveSetting` dos 7 arquivos analisados; iguais em todos)

`jdk.ExecutionSample#period=20 ms`, `jdk.NativeMethodSample#period=20 ms`, `jdk.ThreadPark#threshold=20 ms`, `jdk.JavaMonitorWait#threshold=20 ms`, `jdk.ThreadCPULoad#period=10 s`. Máquina: `CPUInformation hwThreads=4`, `ContainerConfiguration effectiveCpuCount=4`. `DebugNonSafepoints=true` (`jdk.BooleanFlag`, só conferido no bloco-04). O bloco 1 tem 1,4 a 1,8 vezes mais amostras de região por segundo que os outros (369 em 14483 s contra 163 em 10894 s no bloco-04) com o mesmo período; motivo não investigado (é outra execução, `teste8-24h-b`).

Termos: *passada do amostrador* = cada rodada (a cada 20 ms) em que o JFR percorre as threads e tira uma foto da pilha de algumas delas; *safepoint* = ponto do código em que a JVM pode parar todas as threads; *AQS* = `AbstractQueuedSynchronizer`, a base da trava (`ReentrantLock`) e das condições usadas na barreira; *erro de Poisson* = a incerteza natural de uma contagem pequena (para N amostras, cerca de ±raiz(N)).

### 2. Contagem por bloco (verificado, `an-bloco-*.txt`)

| bloco | JFR (s) | amostras de região | com tile na pilha | pares de threads de região a < 20 ms | tile+tile |
|---|---|---|---|---|---|
| 01 (parcial-02) | 14483 | 369 | 65 | 1 | 0 |
| 02 | 5853 | 98 | 21 | 0 | 0 |
| 03 | 10892 | 193 | 29 | 0 | 0 |
| 04 | 10894 | 163 | 25 | 0 | 0 |
| 06 | 10897 | 155 | 40 | 2 | 0 |
| 09 | 10889 | 196 | 37 | 1 | 0 |
| 13 | 814 | 15 | 3 | 0 | 0 |
| **soma** | **64722 (17,98 h)** | **1189** | **220** | **4** | **0** |

Janelas testadas: 1, 5, 10, 20 e 50 ms, por pares (amostra de outra thread a menos de w) e por baldes fixos; o resultado é o mesmo em todas (os 4 pares têm dt de 0,061 a 0,148 ms). As três threads têm amostras de tile em todo bloco de 1,6 h ou mais (linhas `Sample: total` de cada `an-bloco-*.txt`) (o trabalho se reparte entre elas ao longo do tempo), mas nunca duas na mesma passada.

Controle do método: o mesmo agrupamento acha passadas com 2+ amostras de qualquer thread (bloco-04: 6748 de 147684 grupos de 1 ms), então o método detecta simultaneidade quando ela é amostrável.

### 3. Os 4 pares (verificado, `pares-01.txt`, `pares-06.txt`, `pares-09.txt`)

Em todos, uma thread está no lote e a outra está em `Barreira.esperarFase:590` (`condTrabalho.awaitUninterruptibly()`):

- bloco-06 21:36:33.931: #1 `Trabalhador.rodarLote:126` | #2 `AQS.acquire` ← `reacquire` ← `esperarFase:590` (acordou e disputa a trava).
- bloco-06 22:22:14.768: #1 `TileEntityEnderChest.func_145845_h:20` → `WorldServer.func_147452_c` (addBlockEvent) → `GanchosAdiados.eventoDeBloco` → ... `MapaSecoes.vaga` | #2 `AQS.signalNext` ← `enableWait` ← `esperarFase:590` (soltando a trava para estacionar). Único par com tile de um lado.
- bloco-09 06:30:03.096: #2 `OrdenadaJogo$2.vivo:587` ← `Lote.ticar:200` | #3 `ConditionObject.canReacquire` ← `esperarFase:590`.
- bloco-01 01:23:17.000: #3 `Barreira.loteFechado:636` (sinal) ← `rodarLote:155` | #2 (NativeMethodSample) `Unsafe.unpark` ← `signalNext` ← `enableWait` ← `esperarFase:590`.

Atenção: estes pares têm viés de seleção (só aparece quem está num trecho lento de trava ou park, que dura mais que o intervalo entre suspensões). Não servem para estimar com que frequência há sobreposição.

### 4. Por que o zero não informa: resolução do amostrador

- O amostrador do JDK 21 pega no máximo 5 threads em Java e 1 em nativo por período, só threads em `_thread_in_Java` (ExecutionSample) ou `_thread_in_native` (NativeMethodSample), e tira cada amostra suspendendo a thread (`OSThreadSampler : public SuspendedThreadTask`), uma de cada vez. Fonte: [jfrThreadSampler.cpp (jdk21u)](https://raw.githubusercontent.com/openjdk/jdk21u/master/src/hotspot/share/jfr/periodic/sampling/jfrThreadSampler.cpp) (verificado no código-fonte; que este é exatamente o build do teste não foi verificado). Uma thread estacionada não é amostrada.
- Espaçamento entre amostras consecutivas da mesma passada, bloco-04, todas as threads: p10 123 µs, mediana 249 µs, p90 700 µs (n = 6969; `Passo.java`, verificado).
- Trabalho Java por lote (estimativa, não medida direta): amostras com `rodarLote` na pilha × 20 ms ÷ lotes do bloco. Bloco-04: (25 tile + 86 contabilidade + 16 trava no lote) = 127 × 20 ms = 2,54 s ÷ 858676 lotes (lotes publicados final − t0: 892802 − 34126, `bloco-04/periodos/estado-{t0,final}.txt`) ≈ **3,0 µs por lote**. Bloco-09: 166 × 20 ms ÷ 860352 ≈ 3,9 µs. Só a parte de tile: bloco-04 ≈ 0,6 µs por lote (25 amostras; incerteza grande, ~±20% só pelo erro de Poisson).
- Conclusão (inferência): todo o trabalho Java de uma fase (4 lotes ≈ 12 µs) cabe dentro do intervalo típico entre duas suspensões da mesma passada (~250 µs). Mesmo que duas threads rodassem tile juntas, o amostrador quase nunca pegaria as duas. Por isso não calculei "pares esperados": qualquer modelo que suponha amostras no mesmo instante está errado aqui.
- Viés de safepoint: o ExecutionSample do JFR não espera safepoint (suspende a thread), e o JFR tem `DebugNonSafepoints=true`, então a atribuição a quadro inlined é melhor que a de um amostrador por safepoint; ainda assim a linha/método pode cair no vizinho do código realmente em execução (atribuição por debug-info), e amostras cuja pilha não se percorre são descartadas (conhecimento geral do JFR, não verificado neste arquivo). A divisão tile/contabilidade depende dessa atribuição.

### 5. Teto pelos contadores do jogo (verificado; interpretação marcada)

`estado-final.txt` (contadores desde o boot):

- bloco-04: fases 224197 (vazias 928), threads acordadas 265115 → 265115 / 223269 = **1,187 por fase com lote**.
- bloco-09: fases 221741 (vazias 1034), threads acordadas 265569 → 265569 / 220707 = **1,203**.

`cAcordados` conta cada vez que uma thread sai de `esperarFase` com lote ainda sobrando (`Barreira.java:575-588`); o `laco` reconfere e pode não pegar nenhum (`Trabalhador.java:100-106`). Logo é **teto**: no máximo ~19% (bloco-04) a ~20% (bloco-09) das fases tiveram uma segunda thread com lote. Que essa segunda thread tenha rodado tile **ao mesmo tempo** que a primeira não está medido. A thread do servidor acorda `min(n, vivos)` = 3 threads com `condTrabalho.signal()` segurando a trava (`Barreira.java:321-324`); cada uma precisa retomar a trava, uma por vez. Hipótese (não verificada): acordar custa mais que os ~3 µs de um lote, e a primeira thread costuma esvaziar a fase antes das outras chegarem. Os 4 pares do §3 são compatíveis com isso, mas não provam.

### 6. Tempo das threads de região: tile vs barreira

Três relógios diferentes (bloco-04; os outros blocos são parecidos, ver `an-bloco-*.txt`):

| relógio | o que mede | valor | fonte |
|---|---|---|---|
| `ThreadPark` em `esperarFase` | tempo estacionado, só esperas ≥ 20 ms | 10872,5 a 10873,9 s de 10894 s = **99,8%** por thread; ~215600 esperas (uma por tick de 50 ms) | `an-bloco-04.txt` (verificado) |
| `ThreadCPULoad` | CPU da thread (usuário+sistema) ÷ (tempo × 4 CPUs) | 0,000231 a 0,000235 → ~0,00093 de um núcleo ≈ **10 s de CPU por thread** em 3 h (≈47 µs por tick); ~40% em modo sistema | `an-bloco-04.txt`; fórmula em [jfrThreadCPULoadEvent.cpp](https://raw.githubusercontent.com/openjdk/jdk21u/master/src/hotspot/share/jfr/periodic/jfrThreadCPULoadEvent.cpp) (verificado) |
| amostras em Java × 20 ms | tempo em código Java | 163 × 20 ms ≈ 3,3 s nas 3 threads ≈ **1,1 s por thread** | `an-bloco-04.txt` (estimativa) |
| contador do jogo "lotes" | relógio de parede da fase visto pela thread do servidor (`System.nanoTime` em volta de `FaseParalela.rodar`, `OrdenadaJogo.java:285-288`; média em `Painel.java:83`) | 0,300 ms por tick com lote (≈ 67 s por boot) | `estado-final.txt` (verificado) |

A diferença entre os três (≈ 67 s de parede da fase, ≈ 10 s de CPU por thread, ≈ 1 s em Java por thread) sugere que quase todo o custo é acordar, disputar a trava e estacionar (modo sistema, estados da VM fora de `_thread_in_Java`), não tile. Essa explicação **não foi verificada**.

Divisão das amostras em Java (soma dos 7 blocos, 1189 amostras; categorias de `Analisa.java`):

- tile na pilha (`func_145845_h`): 220 (18,5%): mesa 150, baú 40, baú de ender 30 (por bloco em `an-bloco-*.txt`, linha "tile por classe");
- contabilidade do lote (`rodarLote`, `Lote.ticar`, `OrdenadaJogo$2.vivo`, adiados fora de tile): 692 (58%);
- acordar/estacionar (`esperarFase` na pilha): 188 (16%);
- trava/sinal dentro do lote (AQS com `rodarLote`): 71 (6%); trava fora do lote e outros: 18.

Incerteza: 7 a 20 amostras de tile por thread por bloco de 3 h; números por bloco variam por isso.

Em tempo absoluto (estimativa por amostras × 20 ms), bloco-04: tile ≈ 25 × 20 ms = 0,5 s somadas as 3 threads em 3 h, cerca de 0,17 s por thread, ou ~0,0015% do tempo de cada thread; contra **99,8% estacionada** em `esperarFase`. O resto (~0,2%) é acordar, disputar a trava, contabilidade do lote e esperas curtas (< 20 ms, que o JFR não registra).

## O que isso significa para o teste 8 e opções para fechar a 22g

O teste 8 mostra que as 3 threads rodam tile (todas têm amostras de tile) e que 2+ lotes saem por tick, mas **não** demonstra duas threads executando código de tile no mesmo instante. Com tiles da onda 1 (~3 µs por lote), o JFR por amostragem não consegue demonstrar isso, em nenhuma duração de teste razoável.

Opções (decisão do coordenador; não escolhi):

1. **Tile de teste com custo alto** (ex.: classe ou modo de teste cujo tick dure bem mais que 0,1 ms, ou a espera de teste dentro do tick do tile, não fora dele): a sobreposição vira visível no JFR. Já foi tentado com espera de 20 ms por lote (D-79), mas as amostras caíram na espera, não em `updateEntity`; a espera teria de estar dentro do `func_145845_h` ou girando em código Java.
2. **Contador no código** (ex.: quantas threads estão dentro de `Lote.ticar` ao mesmo tempo, máximo por fase): prova direta, mas é código novo no caminho do tick, exige revisão de concorrência e invalida o jar dos testes 6 a 8 (mesmo motivo da decisão 47).
3. **Teste isolado** (`servidor/test.sh`): a pendência 22f (`PROGRESSO.md:82`) diz que duas threads de região em código de jogo ao mesmo tempo só foram vistas "nos testes isolados"; aceitar isso como prova e registrar que o modpack não mostra. Se os testes isolados usam tiles falsos lentos e medem sobreposição: não verificado (não li os testes).
4. **Aceitar como não demonstrado** na primeira entrega (decisão 38a: provar a máquina, não acelerar) e reabrir quando entrar classe com tick caro (onda 2 / funil).

**Recomendação (a decisão é do coordenador):** opção 1 com a espera girando em código Java dentro do tick de um tile de teste, numa cópia de teste curta (minutos bastam se o tick do tile durar alguns ms); não mexe no caminho de produção e dá prova direta no JFR. Se isso não for aceitável por exigir código de teste no jar, opção 4 registrada no `PROGRESSO.md`.

## O que não foi verificado

- Se duas threads de região de fato rodaram código de tile ao mesmo tempo em algum tick do teste 8 (a pergunta da 22g): **não verificado**; o JFR não tem resolução para isso.
- A taxa maior de amostras de região no bloco 1 (mesmo período de 20 ms).
- Se os testes isolados do núcleo usam tiles lentos e provam sobreposição.
- A causa de ~80% das fases terem uma só thread pegando lote (acordar mais caro que o lote): hipótese.
- A explicação da diferença entre os três relógios (parede da fase, CPU, Java).
- O custo por lote (~3 µs) e por parte de tile (~0,6 µs) são estimativas por amostragem (amostras × período), com incerteza de Poisson grande.
- Que o código do amostrador citado (jdk21u master) é idêntico ao do JDK usado no teste (versão exata do JDK do servidor não conferida).
- Os `p8-parcial-05.jfr` dos blocos não foram analisados (o final cobre o bloco). O `p8-final.jfr` do bloco 1 tem 0 bytes; motivo não investigado.
- Blocos com falha e cortados (05, 07, 08, 10 a 12) não foram analisados.
- Atribuição de quadro (tile vs contabilidade) pode errar o método vizinho em código inlined.
