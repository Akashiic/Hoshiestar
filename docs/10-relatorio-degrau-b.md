# Relatório do Degrau B: fase paralela sincronizada com barreira

> **Tema com risco de perder ou duplicar item, energia ou bloco.** Este relatório trata de código que tica blocos do mundo
> em várias threads ao mesmo tempo. Cada número traz a fonte; o que não tem fonte está marcado "não verificado".
>
> 2026-12-02 (final; o teste 8 terminou); 2026-12-05: build do zero, leitura final do JFR e da decisão 48. Plano: `docs/09-plano-degrau-b.md`. Doc do recurso no fork:
> `src/docs/paralelo.md`. Achados numerados: `DIAGNOSTICO.md` §8f (D-64 a D-83). Decisões: `PROGRESSO.md` 37 a 55.
> **Todo número de servidor abaixo é indicação de carga sintética (mundo de teste, mini-bases por comando, bots, cópia de
> `prepare-test-env.sh`), não medição de produção** (decisão 30; plano §12).

**Jar final:** `Hoshiestar-1.7.10-1.0.0-dev-server.jar`, sha256
`e96ae8adaa3a8e2f840e7a2c006475f081ec5313c68ea635757d0d77781527c5` (fork `18a46605`, build com JDK 8; código de produção
congelado em `faeeae17`: de `faeeae17` até `18a46605` só mudaram testes e a doc, `p9/revisao-parteC.md`). Os testes 1 a 5
completos foram feitos no jar `b300ec39…` (passos 7 e 7b, `paralelo.md` §11); no jar final rodou uma **dose curta** dos
testes 1 a 5 e os testes 6, 7 e 8 (D-82). Na dose curta, as leituras do driver (`fotos-main`), os logs e os `caso-*.json` do boot
principal se perderam (defeito da ferramenta, corrigido depois); os números vêm de `t15/b-main-1.log` (11 leituras) e da
contagem offline do mundo, e esse boot não foi refeito: prova mais fraca (`revisao-parteC.md` M6). Recurso desligado por padrão (`paralelo.ligado: false`).
**Conferência do sha256 (build do zero, 2026-12-05):** o jar reconstruído do zero deu outro sha256 (`6e948418…50a1`), mas as
classes são iguais byte a byte; a única diferença é a hora do build gravada dentro do `binpatches.pack.lzma` (e a data de 313
entradas do zip). O jar que vale continua sendo o testado, `e96ae8ad…` (§7).

**Resumo (5 linhas)**
1. A máquina funciona nos testes: até 4 lotes por tick em 1 a 4 threads de região; nada perdido nem duplicado (na onda 1 nenhum item se move dentro da fase).
2. Ganho em produção: **perto de zero**. Só 3 classes vanilla rodam na fase; no modpack 4 de 8 regiões e 132 de 512 tiles.
3. Ganho de máquina provado com espera artificial: ~79,5 ms em série vira 40,33 ms com 3 threads (teste 7, D-82).
4. Limites: a conferência das fotos dos invariantes fica cega 1 s após escrita de fora (decisão 48); o JFR não mostrou 2 tiles ao mesmo tempo, nem no teste 8, porque não tem resolução para isso (pendência 22g aberta, §4.1).
5. Teste 8 (24 h) em blocos no mesmo mundo: **24,03 h somadas, aceito com ressalvas (decisão 55)** (17,97 h em 7 blocos limpos + 6,06 h em 2 blocos com falha aceita; nenhuma perda; mas nenhuma JVM viva por 24 h, maior janela contínua 4,0 h, e depois das 2 primeiras horas nenhuma quantidade medida mudou mais) (§6, §6.6).

**Em uma frase:** a fase paralela com barreira passou nos testes 1 a 5 e 7 (zero perda de item e de energia, zero violação
de tile, paradas limpas; limite: na onda 1 nenhum item se move dentro da fase), mas com só baú, baú de ender e mesa de
encantamento liberados ela não acelera a produção; para haver ganho é preciso liberar tiles de mod, entidades e tratar o que
derruba as regiões. No teste 8 o servidor somou 24,03 h no mesmo mundo, em blocos de até 4 h, sem perder item nem energia
e sem contador fora de zero (aceito com ressalvas pelo coordenador, decisão 55); as ressalvas principais são que
blocos não substituem uma JVM viva por 24 h e que, passadas as 2 primeiras horas, nenhuma quantidade medida (itens, tiles,
energia) mudou mais, então a conservação foi vista com as quantidades medidas paradas (§6.6).

---

## 1. O que foi entregue

Termos (do plano, cabeçalho): **tile** = bloco com dados e tick próprio (baú, máquina). **Fase paralela** = trecho do tick
em que várias threads ticam regiões ao mesmo tempo. **Barreira** = a thread do servidor espera todas acabarem. **Junção** =
trecho em série logo depois, onde o que foi adiado é aplicado. **Lote** = os tiles de uma região neste tick, na ordem
original. **Elegível** = região que passa em todas as condições neste tick. **Guarda** = checagem num ponto de entrada do
mundo. **Pedido delegado** = operação proibida que a thread de região entrega para a thread do servidor rodar. **Thread de
fora** = thread que não é a do servidor nem de região (plugin, rede). **Portão** = onde a thread de fora espera a fase
acabar antes de escrever no mundo. **JFR** = Java Flight Recorder, o gravador de desempenho da própria JVM (tira amostras do
que cada thread faz). **Heap** = memória dos objetos Java; **GC** = coletor de lixo. **Sonda** = programa pequeno do revisor
que tenta provocar um defeito fora do jogo. **Livro-caixa do Mekanism** = soma da energia guardada numa base do Mekanism que
roda em série, usada como controle. Nos testes, **D1/D2** = recurso desligado, **S** = `sombra`, **O** = `sombra_ordenada`,
**P1 a P4** = `paralelo` com 1 a 4 threads. **4/4/132** = regiões elegíveis / lotes / tiles em lote. **2358/364/1731** =
itens nos tiles dos sítios / itens no chão dos sítios / itens do controle em série.

**Boot** = uma partida do servidor, do início até o `stop`. **`uptime`** = há quanto tempo a máquina (aqui, o container) está
ligada. **Driver** = o programa de teste (`p8_24h.py`, decisões 50 e 53e) que conduz o teste, faz as leituras e escreve o resumo. **Thread dump**
= retrato de onde cada thread da JVM está parada naquele instante (`jcmd <pid> Thread.print`); serve para achar travamento.
**t0, h02, m090** = rótulos das leituras do driver: `t0` é a leitura do começo do teste (logo depois do `JFR.start`), `hNN`
a leitura feita NN horas depois do t0 e `mNNN` a feita NNN minutos depois (`p8_24h.py:1297-1301`). **Interpretado** = código
Java executado pelo interpretador da JVM, bem mais lento, em vez do código de máquina gerado pelo JIT (o compilador da JVM em
tempo de execução). **GC locker** = trava que a JVM segura enquanto alguma thread está numa região crítica JNI (código nativo
mexendo direto num array Java); enquanto ela está ativa, o GC não pode mover objetos (`docs/pesquisa/teste8-bloco05-salto-heap.md:27`).
**"Foto" tem três sentidos neste texto:** (1) **foto dos invariantes** = o tamanho das listas do mundo anotado pela própria
fase antes e depois da barreira (§4.2); (2) **leitura** = o que o driver anota de tempos em tempos (contadores, itens,
livro-caixa, heap); os resumos da ferramenta chamam isso de "foto", aqui fica "leitura"; (3) **fotos calibradas** = as do
diferencial aproximado do teste 6 (D-82; método da decisão 49; o termo não é definido nas fontes). **Rótulos de achado** (m1, M3, m-A...) são da
revisão que os deu, e o mesmo rótulo aparece em revisões diferentes; por isso cada um vem com a revisão de origem.

- **Onda 1:** mesa de encantamento, baú (e baú-armadilha) e baú de ender (D-64; `paralelo.md` §0.2). Uma região só é
  elegível se **todos** os tiles dela forem dessas classes; um tile de mod, um spawner ou uma fornalha já derruba a região
  inteira. Baú aberto tira a região inteira do lote até fechar (decisão 46a e 46j).
- **Modos:** `sombra` (só classifica e conta, não muda o jogo), `sombra_ordenada` (roda os lotes na ordem, em série, com os
  adiados), `paralelo` (threads de região de verdade) (`paralelo.md` §0.4).
- **Funil fora** (onda 2 não feita; decisão 39a; D-64). Ver §3.
- **Passos do plano §11:** 0 a 7 feitos e revisados; 7b (complemento) aprovado; 8 não feito (funil); 9 (este) feito: testes 6 a 8 rodados
  no jar final (`PROGRESSO.md`, registro de entregas 2026-11-26 a 2026-12-02).

## 2. Ganho: em produção perto de zero; na máquina, provado

### 2.1 Por que perto de zero em produção

- No perfil de produção, os tiles das classes vanilla somam **0,08%** da thread do servidor (estimativa do levantamento do
  Folia §6, não medido nesta etapa; plano §1; `paralelo.md` §0.7).
- Na carga do modpack de teste (teste 7): **4 de 8 regiões com tile elegíveis (A, B, C, E) e 132 de 512 tiles na fase;
  ganho nenhum** (D-82). No teste 8 o mundo tem a carga sintética a mais e conta 4 de 10 regiões com tile, os mesmos 132
  tiles (resumos dos blocos; decisão 50).
- Com tiles tão baratos, entregar o lote a outra thread custa mais do que ticá-lo: no jar final, a fase com a onda 1 custa
  0,32 a 0,35 ms por tick (D-82). No jar `b300ec39` (passo 7), 0,45 a 0,58 ms contra 0,11 ms do mesmo trabalho em
  `sombra_ordenada` (D-79). Ligar o `paralelo` em produção hoje **só acrescenta custo** (`paralelo.md` §0.7).
- Na produção as regiões elegíveis devem ser raras ou nenhuma (**não medido**): masmorras da camada funda do AkashicBellow e a
  fenda do DimDoors derrubam regiões (D-79, D-81).

### 2.2 Teste 7: o ganho de máquina (D-82, jar final)

4 regiões elegíveis com uma espera artificial de teste de 20 ms em cada lote:

| | tempo |
|---|---|
| desligado (tudo em série) | o tick da dimensão 0 sobe ~79,5 ms (revisão recalculou +79,2 e +79,8 ms, `revisao-parteC.md`) |
| `paralelo`, 1 thread | fase de 80,51 ms |
| `paralelo`, 2 threads | 40,49 ms |
| `paralelo`, **3 threads** (meta ≤ 45 ms, plano §12.7) | **40,33 ms** (4 lotes em 3 threads = 2 rodadas de 20 ms) |
| `paralelo`, 4 threads | 22,50 ms |

Nenhuma região fora das 4 passa de 0,5 ms (o tempo da fase não aparece na conta de região em série) (D-82).

**Custo do recurso ligado sem a espera** (D-82, jar final): `sombra` 0,27 ms por tick (JFR: 4,2 a 4,7% das amostras); fase
vazia 0,17 ms; onda 1 0,32 a 0,35 ms. Abaixo do ruído das medianas do teste 6.

## 3. O que precisa ser liberado para haver ganho

Fonte: `paralelo.md` §0.8 (percentuais são **estimativa** do levantamento do Folia §6, perfil de produção de 84,2 ms por
tick, não medidos).

1. **Tiles de mod**, um a um, com o mesmo protocolo desta entrega (veredito do passo 0 para cada trecho de terceiros, trava de
   SHA-256, `sombra`, `sombra_ordenada`, `paralelo`). Maiores sem estado global: Gendustry 2,65%, transfer nodes do
   ExtraUtils 2,03%, MFR 1,30%, base do DragonAPI 1,16%, Cloche do IE 0,69%, Thermal Assembler 0,30%. Todos os "sem estado
   global" juntos: de ~84 para ~75 ms com 3 threads (estimativa). O Mekanism (11%) tem estado global e só entra com módulo
   próprio.
2. **Entidades que não são jogador**, com os ouvintes de `LivingUpdateEvent` liberados: de ~75 para ~65 ms (estimativa).
3. **Regiões elegíveis de verdade.** O que derrubou regiões no mundo de teste: um `TileEntityRift` do DimDoors (recriado
   pelo `RiftRegenerator`), o spawner da região do spawn, a região protegida do spawn e as masmorras fundas do
   AkashicBellow (spawner e baú em y negativo, criados quando o chunk carrega) (`paralelo.md` §11; D-79; D-81). Qualquer
   tile de classe não liberada derruba a região (`paralelo.md` §0.2).
4. **Antes de liberar classes novas** (pendência 22e; `paralelo.md` §0.8 item 4): fechar o N2 (travamento de três pontas)
   antes de liberar classe que segure trava; veredito do m5 (código de terceiros que roda antes das guardas, D-78) para
   classe que chegue nesses métodos; para classe que mova item na fase, os marcadores por região (decisão 47).
5. Nenhum degrau resolve sozinho: mesmo com tudo isso, sem o Degrau 0 o tick fica acima de 50 ms na estimativa.

**Onda 2 (funil): não entrou.** Vereditos do passo 0 que a seguraram (`passo0-vereditos.md` §3.3, §4 e "Por que o funil fica
de fora"; D-64; decisão 39a):
- **"não verificado"**: bytes finais de `TileEntityHopper` com duas injeções de terceiros no mesmo método (hodgepodge
  `MixinTileEntityHopper` e EtFuturum `MixinTileEntityHopper`) mais os patches do Cauldron; praesidium `writeToNBT` no
  caminho `getOwner` → `CraftBlockState`; mixins em `ItemStack`, `Item`, `InventoryLargeChest`, `CraftInventory*` e
  `CraftBlockState` (não varridos); caminho `getOwner` → `CraftWorld.getBlockAt` → `loadChunk` (bytes finais).
- **"inseguro"** fora da lista fechada: EtFuturum `blockHopperInteraction` com composter (`FakeTileEntityProvider`) no alvo do
  funil (escreve metadado, agenda tick e toca som).
- **"inseguro em trabalhador"**: ChestShop e WorldGuard ouvem `InventoryMoveItemEvent`; GriefPreventionPlus ouve
  `InventoryPickupItemEvent`. Em produção, com esses plugins, toda região com funil ficaria inelegível.
- Se o funil voltar, a contagem de marcadores por região a cada tick volta a ser exigida (decisão 47).

## 4. Limites honestos

### 4.1 O JFR não mostra duas threads em código de tile ao mesmo tempo (pendência 22g; decisão 46d)
Houve 2 ou mais lotes por tick (até 4, média 3,99) e o JFR amostrou até 3 threads de região na fase ao mesmo tempo, mas 76 de
77 e 121 de 125 amostras delas estavam na espera de teste de 20 ms, nenhuma em `updateEntity`: o tile da onda 1 custa
microssegundos e a amostragem não pega (D-79). A concorrência dentro de código de jogo só foi exercitada nos testes isolados
(D-76). **Não verificado no modpack.**

**Teste 8 (JFR de 7 blocos limpos, `docs/pesquisa/22g-sobreposicao-tiles-jfr.md`):** 17,98 h de JFR (duração das gravações;
não confundir com as 17,97 h de servidor dos blocos limpos), 1189 amostras das threads "Hoshiestar Regiao #1..#3". Nenhuma vez
duas threads de região apareceram em código de tile na mesma passada do amostrador (0 pares tile+tile; verificado). Esse zero
**não prova nada**: um lote da onda 1 roda uns 3 µs de código Java (estimativa por amostragem) e o JFR fotografa uma thread por
vez, com ~250 µs (mediana) entre duas fotos da mesma passada; ele não veria dois tiles ao mesmo tempo nem se acontecesse. O que
o JFR mostra: as 3 threads rodam tile em todo bloco de 1,6 h ou mais; cada thread fica 99,8% do tempo estacionada esperando a
fase; pelos contadores do jogo, no máximo 19 a 20% das fases tiveram uma segunda thread pegando lote (teto, não medida de
sobreposição). **A 22g continua aberta.** O relatório da 22g lista 4 opções e recomenda um tile de teste com tick caro numa
cópia curta (ou, se não couber código de teste no jar, aceitar como não demonstrado e reabrir na onda 2); **a escolha é do
coordenador** e não está feita aqui.

### 4.2 Conferência das fotos: dispensa cega de 1 s (decisão 48) e o que sobra
O que é: a fase anota o tamanho das listas do mundo antes e depois da barreira ("foto dos invariantes"); diferença sem pedido
delegado é violação e para o servidor. A revisão final achou o I1: uma escrita legal de thread de fora (plugin, rede) podia
virar "invariante da fase quebrado" e derrubar o servidor (`rev-final-passo9.md` §2; nunca visto no modpack). A correção
(fork `8773874f` + `faeeae17`) fez a escrita de fora anotar a hora; fase que começa menos de 1 s depois **não compara** as
fotos (`paralelo.md` §10.12). Portão e barreira não mudaram.

- **m-A, cegueira de 1 s:** qualquer guarda de escrita de thread de fora, mesmo que não mexa nas listas da foto e em qualquer
  dimensão, desliga a conferência da fase seguinte por até 1 s. Escritas de fora a cada menos de 1 s desligam a conferência
  na prática. Agora é visível: `hoshie paralelo estado` (fases sem conferência, diferenças descontadas, escritas de fora) e
  aviso limitado no log (m3 da revisão do m-A, `rev-mA-t1.md`). Em sondas isoladas da revisão (não no jogo): com uma escrita de fora a cada
  900 ms, 0 de 60 violações de verdade vistas; com escritas de fora sorteadas, 729 de 2 043 violações injetadas não vistas,
  todas contadas em "descontadas" (mesmo m3 da revisão do m-A). Estreitar a dispensa não foi feito (decisão do coordenador).
- **m-B:** escrita de fora parada mais de 1 s entre a guarda e a lista (esperando o monitor dos plugins, pausa longa de GC,
  leitura de disco) ainda dá **violação falsa**: parada limpa, nada perdido (`rev-correcao-i1-t1.md` m-B; sonda com 1 200 ms
  derruba, com 700-800 ms não). **Gatilho real visto em teste:** no teste 8 a leitura de heap da própria ferramenta
  (`GC.class_histogram`, `p8_24h.py:21`) provocou pausas de GC completo de 649 a 1030 ms; a de 1030 ms (bloco 13, 05:28:14 na
  hora local UTC−3 do JFR, `p9/jfr-extr/bloco-13-p8-final.gc`) passou da margem de 1 s. Com escritas de fora em 0 não havia
  escrita em trânsito, então não houve violação falsa (dedução, não observada; §6.3).
- **m-D:** com duas threads de fora a hora anotada pode andar para trás; só vira violação falsa se uma ficar parada mais de
  1 s (mesma família do m-B; não reproduzido) (`rev-correcao-i1-t1.md` m-D).
- **m-F:** o modo `sombra_ordenada` tem a mesma foto **sem** dispensa: escrita de fora entre as duas fotos segue `ao_violar`
  (`rev-correcao-i1-t1.md` m-F; `paralelo.md` §6.4).
- **m-C (corrigido com custo):** as fases do primeiro segundo depois da criação da fase não comparam (`paralelo.md` §10.12).
- **M8:** nenhuma injeção em boot passou pela conferência das fotos; as violações injetadas foram pegas pela guarda do pedido
  delegado. Esse caminho só tem teste isolado (`revisao-parteC.md` M8).
- **Alcance:** nas cópias dos passos 6 a 7b as threads de fora só chegaram a guardas de evento e de pacote, que não anotam
  hora (`paralelo.md` §10.12). O contador de escritas de fora só existe desde `faeeae17`: deu 0 nas 99 leituras dos 15
  consoles em `paralelo` da parte C e nas 10 do ensaio (`revisao-parteC.md`) e nas 52 leituras dos 9 blocos que valem do
  teste 8, mais o religar do bloco 1 (§6). O contador **nunca foi visto subir em boot**, só nos testes isolados (`revisao-parteC.md`, "Não verificado").
  Na produção: **não verificado**.
- Regra das 24 h (decisão 48): "descontadas" > 0 = falha até explicar; escritas de fora crescendo sem parar = falha. O resumo
  do driver não julga a segunda; é lida à mão (decisão 52; `revisao-parteC.md` M4).

### 4.3 Outros limites
- Uma dimensão só; entidades, jogadores, ticks de bloco, tiles de mod e carga de chunk ficam fora da fase (`paralelo.md` §0.7).
- Marcadores por região a cada tick (plano §3 e §12.2) não existem: fora da primeira entrega (decisão 47).
- Menores abertos que não bloqueiam (pendência 22c a 22g; `rev-final-passo9.md` §4: "nenhum virou importante"), entre eles N2
  e m5 (condições do §3 item 4) e o M3 da revisão do passo 6 (desvio do plano §3, aceito porque a onda 1 teve zero violações; decisão 46a).
- Baú aberto por jogador humano: não testado; o bot em criativo abriu e quebrou baús (decisão 46j).

## 5. Testes da §12

| # | Teste | Onde rodou | Veredito | Fonte |
|---|---|---|---|---|
| 1 | Diferencial (S = D1; O = D1; P1 a P4 = O) | completo no `b300ec39` e 7b; dose curta no final | **PASSOU**: zero diferenças nos 192 tiles da montagem; só 120 deles (passo 7) ou 132 (7b e jar final) estavam em lote, e são esses que provam algo do `paralelo`; no jar `b300ec39` e no 7b, no mundo inteiro nenhuma diferença em tile ou posição de lote (só cristais do ChromatiCraft e idade de item, que variam entre execuções iguais). No final (dose curta): P3 × O e P3 × D2 com 0 diferenças nos 192 tiles da montagem; mas no mundo inteiro P3 × O deu 4 blocos e 6 tiles que diferem só nesse par (crescimento de planta `grow`, `lastActive`/`lastTickActive` e blocos que existem num mundo só). Um desses blocos fica no SitioC, região elegível C: (88,4,1743) existe só no O; não é tile da montagem. A revisão marcou esse item como OK (`revisao-parteC.md:29`); a causa não foi verificada | `paralelo.md` §11; decisão 46e; D-73; D-81; D-82; `revisao-parteC.md:29`; `t15/cmp-P3-O-base-D2.txt`; `t15/mca-P3-O-base-D2-linhas.txt` |
| 2 | Conservação (itens e energia) | `b300ec39`, 7b, final, teste 8 | **PASSOU com o corte da decisão 47** (sem marcadores por região): itens dos tiles iguais à base em 27 mundos salvos (passo 7); livro-caixa do Mekanism igual em 16 leituras (7b) e em 17 leituras (final; na dose curta a prova é mais fraca, ver M6 no topo); inclusive depois de `stop` e religar. Desvios: o religar da ferramenta apaga o playerdata, então a conservação depois do religar vale para tiles e chão; itens no chão com o bot longe não observados; uma base de mod só como controle; no teste 8, depois da h02 do bloco 1 nenhuma quantidade medida mudou, então ali a conservação foi vista com as quantidades medidas paradas (carga com todo o minério já fundido; §6.6, ressalva 6). Limite do plano: na onda 1 nenhum item se move dentro da fase | `paralelo.md` §11; decisão 46j; D-82 |
| 3 | Bordas e parada | `b300ec39`, 7b; paradas no final | **PASSOU**: `stop`, SIGTERM, SIGTERM com trabalhador preso, vigia com e sem script, recusa sem `parada`; região juntada em lote; baú aberto sai do lote e volta (~1 a 10 s); corte pelo orçamento entra e sai. Jogador humano: não testado | `paralelo.md` §11; decisão 46j; D-82 |
| 4 | Corrida e estresse (contadores em 0) | `b300ec39`; dose curta no final | **PASSOU**: 5 repetições com 1 a 4 threads; violações, pedidos delegados, portão, E/S de chunks em guarda, invariantes e lotes sujos sem causa = 0; nenhuma violação de tile da onda 1 | `paralelo.md` §11; decisão 46a; D-82 |
| 5 | Mutação (`injetar`) | `b300ec39`; final | **PASSOU**: os seis `injetar` detectados, parada limpa ou rebaixamento, mundo religa; no final, injeções feitas 162 a 445 s depois do boot, todas pegas | `paralelo.md` §11; D-82 |
| 6 | Sem regressão (desligado × jar anterior) | final × `c8125bf6` | **ACEITO COM DESVIO** (não "passou"): medianas final 8,918 / 8,972 / 8,946 ms contra anterior 8,450 / 8,751 / 9,030 ms, +2,3% no total, menor que a variação entre boots do mesmo jar (6,9%), e +3,4% na dimensão 0, onde o recurso roda (`revisao-parteC.md:30`). O D-82 não diz se o 6,9% foi medido no total ou na dimensão 0; por isso a comparação dos +3,4% com o ruído não está estabelecida (não verificado). Diferencial aproximado (decisão 49): entre jars 455 a 617 diferenças, mesmo jar 412 a 621 (recalculado pela revisão; o D-82 escreve "362 a 617", que mistura medidas, `revisao-parteC.md` M2). Uma única posição se separa certinho por jar: o bloco (199,1,144), id 862 nos 4 mundos do jar anterior e 1980 nos 3 do final; a chunk dele foi gerada durante a execução e é 1 das 784 posições que variam nos 7 mundos; a revisão concluiu que é ruído de geração de mundo (`revisao-parteC.md` M9). Desvio: 4 de 6 fotos calibradas passaram de 40 ticks (−45 a −56); o ruído deste mundo é ~8 vezes o da Etapa 2.5, então o diferencial só pegaria regressão grande. Baús de uma coluna da carga deram 39/33 no jar anterior e 38/34 ou 39/33 no final, soma 72 conservada (o mesmo ±1 aparece dentro do jar final): aceito como fase da fornalha, mas fere a letra do critério (i) do roteiro (M3 da parte C) | D-82; decisões 49 e 52; `revisao-parteC.md` M1, M2, M3, M9 |
| 7 | Ganho (meta de máquina) | final | **MEDIDO; meta cumprida** (40,33 ≤ 45 ms). Na carga do modpack: ganho nenhum | D-82; §2 acima |
| 8 | 24 h | final, em blocos | **CUMPRIDO EM BLOCOS, ACEITO COM RESSALVAS (decisão 55)** (não "passou" puro): 24,03 h de servidor no mesmo mundo = 17,97 h em 7 blocos limpos (o bloco 1, de 4,0 h, foi cortado e conta pela 53c) + 6,06 h em 2 blocos que a ferramenta marcou "falhou" e o coordenador aceitou (5: medição de heap; 8: falso positivo do detector); 4 blocos cortados não somam. Zero perda de item e energia, cadeia de continuidade passou, contadores em 0. Ressalvas: nenhuma JVM viva por 24 h (maior janela contínua 4,0 h; limpa 3,03 h); da leitura h02 do bloco 1 até o fim (~22 das 24,03 h) nenhuma quantidade medida mudou (carvão, itens e tiles da carga, controle, sítios, livro-caixa), então nessas horas "zero perda" quer dizer que nada sumiu com as quantidades paradas, não que algo se moveu e se conservou (causa na carga: todo o minério já fundido, verificado; no controle: não verificado; §6.6, ressalva 6); 22g aberta; contador de escritas de fora nunca visto subir; ver §6 | `p9/provas-24h/resumo-blocos.txt`; resumos e `series.jsonl` dos blocos; decisão 53; `PROGRESSO.md:197-209` |

## 6. Teste 8 (24 h) em blocos

**Por quê** (decisão 53): o container da sessão é reiniciado pelo ambiente e cada reinício mata o servidor, mesmo com vigia em
segundo plano. A primeira amostra deu vida de ~4h22, mas no bloco 3 o container passou de 4,25 h sem reiniciar: os
reinícios não têm vida fixa (`PROGRESSO.md`, decisão 53 e registro do bloco 3). A 1ª partida sumiu no preparo (não vale) e a 2ª foi cortada às 4 h
(`PROGRESSO.md`, registro 2026-11-30 e 2026-12-01). 24 h contínuas não cabem aqui; o admin escolheu somar 24 h de servidor em
blocos no mesmo mundo.

**Como** (decisão 53a-e): cada bloco começa do mundo deixado pelo `stop` limpo do anterior (nunca da base); a 1ª leitura do
bloco tem de bater com a contagem do mundo parado do anterior (tiles e chão dos sítios, controle, carga, livro-caixa), senão o bloco
falha; depois de cada `stop` limpo guarda-se uma cópia do mundo; bloco cortado não conta e o seguinte recomeça da última
cópia, com uma exceção: o bloco 1 (a 2ª partida, cortada) conta pela decisão 53c; o executor confere o `uptime` e não
começa bloco que não cabe na vida estimada. Leituras a cada 30 min do bloco 2 em diante (o bloco 1 tem só t0, h02 e
h04); contadores julgados por bloco. Carga: mini-bases, carga sintética (2 bases, 2 bots) e 4
andarilhos (`provas-24h/driver.log:14,22`; `bloco-02/progresso.log:9`; `bloco-03/progresso.log:5,8`; decisão 50). Mudança só na ferramenta de teste, nunca no servidor. A ferramenta passou por revisão opus (2 rodadas) e
três revisões de concorrência fable, com os importantes corrigidos (`PROGRESSO.md`, registro 2026-12-01).

**O que blocos NÃO mostram** (decisão 53d): não há uma JVM viva por 24 h. Inclinação do heap, threads, descritores de
arquivo (fds) e contadores recomeçam a cada boot; um vazamento lento ou um contador que só sobe depois de muitas horas
contínuas pode não aparecer. A maior janela contínua é a do maior bloco; a maior janela **limpa** é a do maior bloco que terminou com `stop`.

| Bloco | Horário (UTC) | Horas de servidor | Fim | Resultado | Notas |
|---|---|---|---|---|---|
| 1 (2ª partida, `teste8-24h-b`) | 2026-11-30 22:15:58 a ~02:17:47 | **4,0 h** | **cortado** pelo reinício do container | todos os critérios passaram menos a duração; contado pela decisão 53c (as linhas "JVM saiu com stop" e "depois de stop e religar" do resumo valem para o boot de fechamento); mundo religado recontou 2358/364/1731 | 3 leituras (t0, h02, h04); resumo: FALHAS (1), "HA ITEM QUE FALHOU" (a JVM não estava viva na retomada, 02:18:40), por isso só conta pela 53c; heap +6,6 MiB/h; tick 26,5 e 24,6 ms em h02/h04 (`PROGRESSO.md`); fases sem conferência/escritas de fora 1/0 em cada leitura |
| 2 | 04:27:50 a 06:06:34 | **1,63 h** (1,6285) | limpo, tempo cumprido (encurtado pela guarda do uptime) | TUDO PASSOU; continuidade contra o mundo parado do bloco 1 | 5 leituras; heap +11,8 MiB/h; 1 alerta "visão no jogo não confere" (abaixo); 2/0 em cada leitura; rodou o driver antigo, carregado antes das duas correções importantes do executor (do bloco 3 em diante vale o novo) |
| 3 | 07:15:46 a 10:18:26 | **3,03 h** (3,0282) | limpo, tempo cumprido | TUDO PASSOU; continuidade contra o mundo parado do bloco 2; 0 alerta | 7 leituras; heap −5,4 MiB/h; tick 20,5 a 38,9 ms fora do t0 (`progresso.log`); 2/0 em cada leitura |
| 4 | 11:30:12 a 14:32:57 | **3,03 h** (3,0288) | limpo, tempo cumprido | TUDO PASSOU; continuidade contra o mundo parado do bloco 3 | 7 leituras; heap vivo 1570 a 1592 MiB (`progresso.log`), −8,7 MiB/h; tick 21,6 a 27,3 ms fora do t0; 1 alerta de visão (o mesmo chunk (0,0)); 1/0 em cada leitura; aviso do revisor: um `find /` dele rodou 2 a 3 min em segundo plano durante este bloco; as leituras de 30 em 30 min não mostram pico, e um pico entre leituras não foi procurado |
| 5 | 15:42:04 a 18:44:45 | **3,03 h** (3,0284) | `stop` limpo; ferramenta marcou **"falhou"**; **aceito** pelo coordenador | todos os critérios passaram menos "sem vazamento"; continuidade contra o bloco 4 | a leitura final deu 4426 MiB vivos contra ~1560 nas outras 6 (`PROGRESSO.md:204`): o `GC.class_histogram` não fez o GC completo (console: "GC locker is held; pre-dump GC was skipped") e contou lixo; **erro de medição**, não vazamento (`docs/pesquisa/teste8-bloco05-salto-heap.md`). O "últimos 2993 MiB, +1137,7 MiB/h" do resumo é a média das duas últimas leituras, que inclui essa ((1560 + 4426) / 2; `p8_24h.py:1736-1745`). Ferramenta corrigida para invalidar e repetir leitura com GC pulado (fork `0c21bdba`) e bloco aceito (`--aceitar-falha 5`; `PROGRESSO.md:205`); tick 22,5 a 29,7 ms; 2/0 |
| 6 | 19:54:25 a 22:57:09 | **3,03 h** (3,0296) | limpo, tempo cumprido | TUDO PASSOU; continuidade contra o bloco 5; 0 alerta | primeiro bloco com a leitura de heap corrigida, todas válidas na 1ª tentativa (`PROGRESSO.md:206`); heap vivo 1571 a 1587 MiB, −8,8 MiB/h; tick 21,2 a 29,5 ms; 1/0 |
| 7 | 2026-12-02 00:06:02 a 01:42:55 | não soma (~1,6 h de teste) | **cortado** pelo reinício do container (~01:42) | leituras até m090 normais | 4 leituras; tick 17,7 a 25,9 ms; heap vivo 1566 a 1580 MiB; contadores em 0; 2/0. O bloco 8 recomeçou do snapshot do bloco 6 (`PROGRESSO.md:207`). Vida do container nesta amostra: ≥ 23,39 h (`resumo-blocos.txt`) |
| 8 | 01:53:27 a 04:56:09 | **3,03 h** (3,0285) | `stop` limpo; ferramenta marcou **"falhou"**; **aceito** pelo coordenador | todos os outros critérios passaram; continuidade contra o bloco 6 | as 6 "linhas nossas" não são exceção: são quadros `hoshiestar.orcamento.ComandoRegioes`/`ComandoHoshie` dentro das amostras de pilha do vigia, num tick lento de 3532 ms no t0 (`provas-24h/bloco-08/vigia-tick-lento-t0.txt`, `excecoes-nossas.txt`); falso positivo do detector (`--aceitar-falha 8`, `PROGRESSO.md:208`); heap vivo 1555 a 1570 MiB, −4,9 MiB/h; tick 18,6 a 23,9 ms; 4/0 |
| 9 | 05:06:21 a 08:08:57 | **3,03 h** (3,0273) | limpo, tempo cumprido | TUDO PASSOU; continuidade contra o bloco 8; 0 alerta | 7 leituras; heap vivo 1558 a 1574 MiB, −9,1 MiB/h; tick 21,6 a 32,7 ms; 3/0 |
| 10 a 12 | 08:08:59 a 08:11:00 | não somam | **cortados** no preparo, sem ligar servidor | o driver recusa começar com pouco disco ("pouco disco livre para comecar: 4.3 GiB", resumos dos blocos 10 a 12) | o executor parou pela regra de 3 cortes seguidos; disco liberado e relançado com `--max-cortados 10` (`PROGRESSO.md:209`). O `console-principal.log.gz` deles repete as linhas do bloco 9 (mesmo "Done" às 02:00:23): não é leitura. O "F" de "descontadas", livro-caixa etc. desses blocos no `resumo-blocos.txt` é falta de leitura, não valor errado |
| 13 | 08:26:41 a 08:41:20 | **0,23 h** (0,2287) | limpo, tempo cumprido | TUDO PASSOU; continuidade contra o bloco 9 | bloco curto que fecha as 24 h (722 s pedidos); 2 leituras; heap vivo 1547 e 1564 MiB (`progresso.log`): os +87,4 MiB/h do `resumo-blocos.txt` vêm de 2 pontos em 14 min e são só informativos (o critério de vazamento fica INFORMATIVO com menos de 3 pontos válidos); tick 21,7 ms no final; 2/0 |
| **Total** | 2026-11-30 22:15 a 2026-12-02 08:41 | **24,03 h** de servidor no mesmo mundo = **17,97 h** em 7 blocos limpos (1, 2, 3, 4, 6, 9 e 13; o bloco 1 foi cortado e conta pela 53c) + **6,06 h** em 2 blocos com falha aceita (5 e 8). **4 blocos cortados** não somam (7, 10, 11 e 12) | | **cumprido em blocos, com ressalvas** (veredito abaixo) | maior janela contínua: **4,0 h** (bloco 1, cortado); maior janela **limpa**: **3,03 h** (empatam os blocos 3, 4, 6 e 9; o maior é o 6, 3,0296 h) (`resumo-blocos.txt`: "MAIOR JANELA CONTINUA: 4.00 h") |

Contas: 4,0 + 1,6285 + 3,0282 + 3,0288 + 3,0296 + 3,0273 + 0,2287 = 17,9711 h; 3,0284 + 3,0285 = 6,0569 h; soma 24,028 h
(`resumo-blocos.txt`: "horas limpas: 17.97 h ... blocos com falha: 2 (6.06 h)"). Blocos 2 a 13: horas de servidor que o driver
grava, do t0 ao pedido de `stop` (`p8_24h.py:1392`; campo `horas` do `blocos.json`). **Bloco 1: as 4,0 h não vêm do driver;**
foram registradas à mão ao lançar a cadeia (`blocos-24h/eventos.log:2`, "bloco inicial registrado ... 4.00 h"; `blocos.json`,
`"inicial": true`; decisão 53c). No boot principal do bloco 1 não houve pedido de `stop` (a JVM morreu no reinício do container; a linha "JVM saiu com 'stop'
PASSOU" do resumo dele é do religar), e o resumo dá "4.28 h de teste ate o fechamento" (t0 22:15:58 a 02:32:32). A última
leitura com a JVM viva foi a h04, às 02:17:21, 4,02 h depois do t0 (`teste8-24h-b/progresso.log`): as 4,0 h registradas à mão
não passam do que a JVM viveu comprovadamente. A sobra sobre 24 h é só 0,028 h: o total depende desse valor registrado à mão.

Em todos os blocos que valem (1 a 6, 8, 9 e 13; `resumo.txt` de cada bloco e `resumo-blocos.txt`): jar `e96ae8ad…27c5`,
modo `paralelo`, 3 threads; 4 regiões elegíveis de 10 com tile, 4 lotes, 132 tiles em todo período; 0 crash, 0 deadlock nos
thread dumps, `kills []`; contadores e "descontadas" em 0; livro-caixa do Mekanism 4,96E10 J em todas as leituras; 2 358 itens
nos tiles dos sítios; carga em série sem perda (carvão só cai por queima); cadeia de continuidade PASSOU. Mas da leitura h02 do
bloco 1 em diante nenhuma dessas quantidades mudou (§6.6, ressalva 6). Exceção nossa: 0
linha em todos menos o bloco 8 (6 linhas, falso positivo, acima). Threads da JVM 336 a 353 e fds 1 081 a 1 112 por leitura
(linha "threads e fds estaveis" do `resumo.txt` de cada bloco; as linhas "periodo" do `progresso.log` dão threads 333 a 349, e
a diferença entre as duas fontes não foi investigada);
na primeira leitura de cada boot as threads ficam um pouco acima e os fds um pouco abaixo do resto, depois estáveis dentro do
bloco. Tick médio (o `forge tps` que o driver lê, `p8_24h.py:968-974`) de 18,6 a 38,9 ms nas leituras fora do t0
(`progresso.log` de cada bloco); no t0 a média fica de 37,6 a 214,5 ms (o t0 tem o tick lento descrito abaixo; que ele
explique toda a diferença: não verificado).

**Alerta "visão no jogo não confere"** (blocos 2 e 4 e 2 de 3 boots do ensaio; não nos outros blocos): a região com 1 chunk é a
seção da origem (dim 0, x 0..255, z 0..255), com só o chunk (0,0), gerado e nunca povoado; algum código pede esse chunk, não
a visão de um bot. Quem pede: **não verificado** (não é o fork). A visão confere; a conferência da ferramenta é rígida demais.
Não muda o conjunto elegível (a região tem 0 tiles) nem as medições. Decisão do coordenador: não mexer na ferramenta durante a
cadeia (`PROGRESSO.md`, registro 2026-12-01 "causa do alerta").

### 6.1 Escritas de fora: lidas à mão em todos os blocos (decisões 48 e 52)

A regra da decisão 48 é: "escritas de fora crescendo sem parar = falha"; o resumo do driver não julga isso, por isso a série
foi lida à mão (análise de um investigador pedida pelo coordenador, 2026-12-02, sem arquivo de relatório próprio; comandos abaixo).

- **Resultado (verificado):** "escritas de fora (hora anotada) 0" e "diferenças descontadas 0" em **todas** as leituras: 52
  nos 9 blocos que valem (3 + 5 + 7 + 7 + 7 + 7 + 7 + 7 + 2) e 4 no bloco 7 cortado. Comando:
  `grep -l "escritas de fora (hora anotada) 0" periodos/estado-*.txt` e `grep -c "escritas de fora 0;" progresso.log` em
  cada bloco (contagens iguais ao número de leituras). As primeiras leituras do console de cada boot e o religar do bloco 1
  (`console-religar.log.gz`) também dão 0.
- **Reconferido em 2026-12-05 (verificado; julgamento opus do passo 9 e de novo nesta revisão):** a linha "fotos dos
  invariantes" de todos os `estado-*.txt` lida inteira com `grep` e `sort | uniq -c`, não por amostra: as mesmas 52 leituras nos blocos que valem (b01 3,
  b02 5, b03 a b06, b08 e b09 7 cada, b13 2) e 4 no bloco 7, todas com "diferenças descontadas 0" e "escritas de fora 0"
  (`p9/blocos-24h/bloco-*/periodos/estado-*.txt` e `p9/teste8-24h-b/periodos/estado-*.txt`; 56 leituras ao todo,
  como na tabela de `p9/extracao-final.md`). Os blocos 10 a 12 não têm leitura (o driver recusou começar por pouco disco, 4.3 GiB;
  `resumo.txt` e `progresso.log` deles): o "F" deles no `resumo-blocos.txt` é falta de leitura. **Decisão 48: passou** (descontadas 0;
  escritas de fora sem crescer).
- O contador só sobe (`FaseParalela.java:595-598`), então 0 constante quer dizer que não cresceu: **pela decisão 48, não há
  falha**.
- **Limite:** um contador sempre em 0 não separa "nenhuma escrita de fora" de "carimbo que não dispara". No teste 8 não houve
  injeção de escrita de fora para provar o carimbo no boot; ele só foi visto subir nos testes isolados (§4.2). **Não verificado
  em boot.**
- Relógios: o console usa hora local (UTC−3); `progresso.log`, `driver.log` e os dumps usam UTC.

### 6.2 Fases sem conferência: 1 a 4 por boot, explicadas pelo primeiro segundo

- **Valores (verificado; iguais do t0 ao final em cada boot; reconferidos em 2026-12-05 na mesma extração do §6.1):** bloco 1 = 1; 2 = 2; 3 = 2; 4 = 1; 5 = 2; 6 = 1; 7 = 2;
  8 = 4; 9 = 3; 13 = 2; religar do bloco 1 = 4 (linha "fotos sem conferencia" de cada `resumo.txt`; `console-religar.log.gz`).
  O número fica fixo desde a primeira leitura do driver (`inicio-estado.txt`; no bloco 1, `inicio-antes-da-carga-estado.txt`),
  feita 4,4 a 7,5 min depois do "Done" (hora do console nos dois; bloco 1: "Done" 19:04:00 e leitura 19:11:32, ~7,5 min; pela
  linha INICIO do `progresso.log`, 22:11:52 UTC, ~7,9 min; blocos 2 e 4, ~7 min; os outros, ~4,5 min).
- **Por que o número não cresce (verificado no código):** o único incremento é `cFasesSemConferencia.incrementAndGet()` em
  `FaseParalela.java:424`, chamado quando `semConferencia()` (`FaseParalela.java:476-489`) devolve um motivo. São três: (1)
  fase abortada ou parada pedida (`:477-478`); (2) escritas de fora > 0 com a última a menos de 1 s (`:121`, `:481`, `:486`);
  (3) fase criada há menos de 1 s (`:482-484`). A criação é marcada uma vez por JVM (`ParaleloJogo.java:124-133`), por isso o
  contador é por boot.
- **Causa por exclusão:** (2) exige escritas de fora > 0, que ficaram em 0; (1) só liga na parada (`FaseParalela.java:793`,
  `:808`; `ParaleloJogo.java:222-237`; `Barreira.java:928-938`), e nenhum `stop` veio antes da primeira leitura, com os lotes
  seguindo 4/132 até o fim. Sobra só (3): **o número é quantas fases começaram no primeiro segundo depois da criação da fase**.
  É dedução a partir do código e dos contadores, não leitura direta (o contador não escreve log).
- Hora da primeira fase (verificado, pelos `elapsed=` dos thread dumps do período 00): 6,3 a 10,9 s depois do vigia ligar,
  dentro da carência de 30 s do vigia, uns 20 a 40 s depois do "Done".
- **Por que um boot dá 1 e outro 4: não verificado.** A hipótese do tick lento da carência caiu com o religar do bloco 1
  (2683 ms e 4); não há medição tick a tick desse trecho (o JFR só começa no t0).
- **Algum caso indica problema? Não (verificado):** em todas as leituras, descontadas = 0 e pedidos delegados = 0, e não há
  linha "nao as comparou" nem "invariante da fase quebrado" nos consoles. As fases sem conferência tinham fotos iguais; o
  custo é só alguns ticks sem a rede de segurança das fotos logo depois de cada boot, como a decisão 48 previa. Os 4 do bloco 8
  não têm relação com o falso positivo desse bloco.
- **Correção do D-82:** o D-82 escreve "1/0/0 (só a primeira fase sem conferência)". O teste 8 mostra 1 a 4 por boot; a regra
  certa é a do m-C (§4.2; `paralelo.md` §10.12): "as fases do primeiro segundo". Vai como nota no D-83.

### 6.3 Pendência 22g e heap pelo JFR

- **22g:** ver §4.1. O JFR de 7 blocos limpos não tem resolução para mostrar dois tiles ao mesmo tempo; a 22g segue aberta
  e a opção para fechá-la é decisão do coordenador (`docs/pesquisa/22g-sobreposicao-tiles-jfr.md`).
- **Heap (verificado, `progresso.log` e resumos):** heap vivo depois de GC de 1 555 a 1 592 MiB em todas as leituras dos
  blocos 1 a 4, 6, 8 e 9 (bloco 5 sem a leitura inválida: 1 557 a 1 574; bloco 13: 1547 e 1564), e inclinação de −9,1 a
  +11,8 MiB/h nesses 7 blocos, abaixo do limite de suspeita do driver (> 20 MiB/h e +25%; o driver descarta as 2 primeiras
  leituras quando há 6 ou mais, `p8_24h.py:1739-1740`). O bloco 5 é erro de medição (acima); o bloco 13 tem 2 pontos e só
  informa. Vazamento lento que só
  apareceria numa JVM viva por 24 h: blocos não mostram (decisão 53d).
- **Pausas de GC pelo JFR (verificado em 2026-12-05):** eventos `jdk.GarbageCollection` extraídos em `p9/jfr-extr/*.gc`
  (18 gravações); para não somar parcial e final do mesmo bloco foram contadas as 10 que cobrem cada bloco: a final dos
  blocos 2 a 6, 8, 9 e 13 e a parcial dos blocos 1 e 7 (o 1 tem a final vazia, o 7 foi cortado). Toda pausa de 500 ms ou mais
  é `G1Full` com causa "Heap Inspection Initiated GC": 55 pausas, de 649 a 1030 ms, uma por leitura de heap do driver
  (3 no bloco 1, 5 no 2, 7 em cada bloco de 3 h, 4 no 7, 2 no 13; 6 no bloco 5, que teve uma leitura com o GC pulado, acima;
  55 pausas para 56 leituras). **Quem provoca essas pausas de quase 1 s é a leitura de heap da ferramenta** (`GC.class_histogram`,
  `p8_24h.py:21`), não o jogo. Fora delas, a maior pausa foi 80,1 ms (bloco 5, causa "G1 Evacuation Pause"); nas outras 9
  gravações a maior fica entre 44,8 e 69,0 ms, sempre `G1Old` por "CodeCache GC Threshold". `jdk.ThreadPark`: 2,19 a 2,20
  milhões por bloco de 3 h (coerente com as threads 99,8% estacionadas, §4.1); `jdk.JavaMonitorEnter`: 4 a 27 por gravação,
  desprezível (`p9/jfr-extr/*.summary`). As amostras das threads de região contadas na extração diferem da análise da 22g em
  1 amostra nos blocos 1, 6 e 9 (368/369, 154/155, 195/196): não reconciliado; não muda o "0 tile+tile" nem o total da 22g.
- O `p8-final.jfr` do bloco 1 tem **0 bytes**; os 285 730 093 bytes que o resumo do bloco 1 chama de "JFR final" são do
  `p8-parcial-02.jfr` (`ls -la teste8-24h-b/jfr`). Por que o final ficou vazio: não verificado.

### 6.4 Tick lento no t0 (2 a 6 s)

Análise por investigador, 2026-12-02, sem arquivo de relatório próprio; scripts em
`scratchpad/inv-tick-t0/scripts/` (`es.py`, `cnt.py`, `interp.py`, `mods.py`, `rel.py`).

- **Onde (verificado):** em todos os 10 blocos rodados há um tick lento no t0, de 2,2 a 6,4 s (relatórios "TICK LENTO #" do
  vigia nos consoles; ex.: bloco 8 #6433, 3532 ms), 2 a 4 s depois do `JFR.start` do driver, 6 a 12 min depois do "Done" (do "Done", hora do console, UTC−3, ao
  `JFR.start`, hora do `progresso.log`, UTC: ~6 min em 7 dos 10 blocos, ~8,5 min nos blocos 2 e 4, ~12 min no bloco 1; no
  bloco 8, "Done" às 22:47:31 e o tick às 22:53:27 a 22:53:31, hora do console). O registro do `PROGRESSO.md:208` diz "logo
  depois do boot"; o certo é no t0.
- **O que a thread do servidor fazia (verificado, JFR do bloco 8):** 40 de 43 amostras processavam pacotes de movimento dos
  jogadores (rede; custo espalhado por vários mods: AM2 12, Aether 7, PlayerAPI 6, ProtocolLib 6, OpenComputers 3, outros 1
  cada). 0 amostra no `hoshie regioes`: pela ordem do tick (`DedicatedServer.java:424-425`) o comando roda depois da rede e
  cabe em **no máximo ~300 ms** (limite superior, não custo medido). As 6 linhas "nossas" do bloco 8 vêm daí: o vigia amostrou
  a pilha quando o comando rodava.
- **Causa provável, não provada:** o `JFR.start` redefine classes (operação `RedefineClasses` de 126 ms às 22:53:27.676), a
  JVM descarta código compilado, o tick roda interpretado (63% dos quadros da thread do servidor interpretados no tick lento, 30 de 43
  amostras com o topo interpretado; um minuto depois, 11% dos quadros e 2 de 312 topos) e os pacotes dos bots se acumulam. Correlação de 10 em 10 blocos, mas falta um controle (t0 sem
  `JFR.start`, ou JFR ligado junto com a JVM).
- O índice de jars do vigia ("montado em 1540 ms") é feito na thread "Hoshiestar Vigia", depois que o tick acaba
  (`Vigia.java:290-312`; `NucleoVigia.java:206-214`, `:476-492`): não alonga o tick.
- **Outros ticks lentos (verificado):** um `save-all` do driver a cada ~30 min trava 3,3 a 6,2 s; o login dos bots no boot dá
  um de 2,3 a 5 s; o autosave do próprio servidor deu 2 de ~4 s no bloco 4 (#12000 e #24000). Combina com o D-59 ("save-all
  trava o tick por 1 a 4 s").
- **Para produção:** o `hoshie regioes` não é risco (barato e só quando alguém digita; com o orçamento desligado, padrão do
  1.0, devolve uma linha só, `ComandoRegioes.java:53-57`). Pesam o save/autosave (~4 s com estes mods) e ligar o JFR com o
  servidor rodando: para observar produção, iniciar o JFR junto com a JVM ou aceitar um soluço de 2 a 6 s.

### 6.5 Defeitos da ferramenta de teste que ficam

Nenhum deles muda servidor nem medição de conservação; ficaram de fora durante a cadeia por decisão do coordenador.

1. **Detector de "exceção nossa"** conta qualquer linha com classe `hoshiestar.*`, inclusive as amostras de pilha dentro do
   relatório do vigia (falso positivo do bloco 8; `PROGRESSO.md:208`). **Recomendação:** ignorar os blocos do vigia (entre o
   cabeçalho "TICK LENTO" e o fim do relatório) e contar só pilhas de exceção.
2. **Conferência de visão** rígida ("nenhuma região abaixo de 81" e dependente das 10 regiões mais pesadas): alerta por causa
   do chunk (0,0) (blocos 2 e 4). **Recomendação:** conferir só as regiões que têm bot (`PROGRESSO.md:201`).
3. Menores já registrados da ferramenta de blocos e da leitura de heap (`PROGRESSO.md:198-199`, `:205`): trava por pasta e
   não por cópia, `.bash` sem conferir arranque, `progresso.txt` pode voltar no tempo, testes da leitura de heap pulam sem os
   arquivos do bloco 5, agregador não conta leituras inválidas.
4. **Recomendação de teste:** o `JFR.start` com o servidor já rodando (no t0, 6 a 12 min depois do "Done", §6.4) parece gerar o tick lento do t0; em testes futuros, ligar o JFR
   na linha de comando da JVM (ou começar as medições depois desse tick).

### 6.6 Veredito do teste 8

**Aceito em blocos, com ressalvas, pelo coordenador (decisão 55; §7).** O que passou: 24,03 h de servidor no
mesmo mundo com o `paralelo` ligado (3 threads), sem perder nem duplicar item ou energia (livro-caixa, itens dos sítios,
controle e carga iguais em todas as leituras e em toda a cadeia de continuidade; mas ver a ressalva 6), sem crash, sem
deadlock, sem `kill` nosso (2 JVMs morreram no reinício do container, nos blocos 1 e 7; a do bloco 1 conta, pela 53c), com
contadores, descontadas e escritas de fora em 0 e o conjunto elegível 4/4/132 do começo ao fim. As ressalvas:
1. Não houve uma JVM viva por 24 h: a maior janela contínua é 4,0 h (limpa: 3,03 h); um vazamento ou contador que só sobe
   depois de muitas horas pode não aparecer (decisão 53d).
2. Dois blocos (5 e 8) terminaram "falhou" na ferramenta e foram aceitos pelo coordenador, com causa explicada (erro de
   medição de heap; falso positivo do detector).
3. A 22g segue aberta: o teste não mostra dois tiles rodando ao mesmo tempo (§4.1).
4. O contador de escritas de fora nunca foi visto subir num boot; o caminho da conferência das fotos com escrita de fora não
   foi exercitado no jogo (§4.2, M8).
5. Carga sintética numa cópia de teste: indicação, não produção.
6. **A conservação foi vista com as quantidades medidas paradas na maior parte do tempo.** Entre o t0 e a h02 do bloco 1,
   o carvão da carga caiu de 744 para 192, o do controle de 185 para 153, os itens da carga de 6376 para 5824 e os do controle
   de 1763 para 1731 (a energia NBT do controle também passou de 49 600 000 830 para 49 600 000 840 J: só registro, causa não
   verificada). Da h02 do bloco 1 até o fim (51 das 52 leituras dos blocos que valem, todas menos o t0 do bloco 1) nenhuma
   quantidade medida mudou: carvão 192 e 153, itens da carga 5824 e do controle 1731, tiles da carga 417 e do controle 396,
   itens e chão dos sítios 2358 e 364, livro-caixa 4,96E10 J (um valor só em todo o teste), energia dos cubos isolados da
   carga 4 000 000 J (`resumo-blocos.txt`, "carvao so cai" e "livro-caixa constante"; `series.jsonl` de cada bloco, lido por
   script; `progresso.log`). Ou seja, em cerca de 22 das 24,03 h nada do que se mede se mexeu, e "iguais em todas as
   leituras" nessas horas mostra que nada sumiu nem duplicou, não que algo se moveu e se conservou. Os tiles que rodam na fase
   (baú, baú de ender, mesa de encantamento) não movem item na onda 1 de qualquer jeito (§1); o movimento medido era o da
   carga e do controle, que ficam fora da fase (para a carga, "em serie: None (inferido...)" no `progresso.log` do bloco 1:
   inferido pelo driver, não provado).
   **Causa, carga (verificado):** a carga fundiu todo o minério até a h02 do bloco 1. Pelo `fotos/fotos.jsonl` (campo
   `carga_mapa`, por id de item): t0 = minério 4392, lingote 216, carvão 744, pedregulho 1024; h02 em diante = minério 0,
   lingote 4608, carvão 192, pedregulho 1024 (bloco 1; o mesmo mapa em todas as leituras dos blocos 2, 5, 9 e 13, conferidos).
   **Causa, controle: não verificado.** O controle parou com minério sobrando: `ctl_mapa` passa de minério 538 / lingote 229 /
   carvão 185 no t0 para 276 / 491 / 153 na h02 e fica assim (mesmos arquivos).

## 7. Critério de pronto da §13, item a item

| Item | Situação | Fonte |
|---|---|---|
| Isolados verdes nos JDKs 8 e 21 | **cumprido**: `test.sh --completo` com mods, `SAIDA=0`, JDK 8 e 21; `TesteBytecodeFinal` com o dump do jar final 37 ok nos dois JDKs (o `--completo` usou o dump antigo do passo 7; o novo foi rodado à parte). Daqui em diante o JDK 8 sai do `test.sh` (decisão 51) | `p9/testsh-completo.log` (fim); `PROGRESSO.md` registro parte C; `revisao-parteC.md` |
| Revisões de concorrência sem achado importante aberto | **cumprido**: revisão final do conjunto (fable novo, sobre `27ea3d26`) reprovou com 1 importante (I1); correção `8773874f` aprovada por outro fable sem importante; `faeeae17` aprovada por outro fable sem importante (revisões só do diff, decisão 40b); julgamento da parte C (opus) aprovou com ressalvas, sem importante. Ficam menores: m-B, m-D e m-F da revisão da correção do I1; M1 a M10 da parte C; pendência 22; da revisão final, m2 (a 1ª ocorrência de cada guarda segura a thread de fora por milissegundos), m4 (dois itens da pendência 22c já corrigidos no código), m5 (`test.sh` sem `HOSHIE_LIBS`/`HOSHIE_PARALELO_DUMP` pula quatro testes só com aviso) e m6 (`TesteVigiaNucleo`, do recurso vigia, falha com a máquina ocupada); da revisão do m-A, m1 (duas garantias do aviso sem teste), m2 (log que falha gasta a vez do aviso) e m4 (item do resumo do driver não olha o religar; o veredito geral falha mesmo assim) | `rev-final-passo9.md` §1; `rev-correcao-i1-t1.md` §1; `rev-mA-t1.md` §1; `revisao-parteC.md` |
| Testes 1 a 6 e 8 passando para as 3 classes da onda 1 | **cumprido com ressalvas (decisão 55)** (pela letra, "passando", nem o 6 nem o 8 são um "passou" puro): 1 a 5 passaram; 6 **aceito com desvio**; 8 **cumprido em blocos, com ressalvas** (24,03 h somadas; 2 blocos com falha aceita; nenhuma JVM viva por 24 h; quantidades medidas paradas da h02 do bloco 1 até o fim, §6.6 ressalva 6; 22g aberta) | §5; §6.6 |
| Teste 7 medido e registrado | **cumprido** (meta de 45 ms fechou) | D-82 |
| Nenhum `kill` fora dos casos do `CLAUDE.md` | **cumprido no que está registrado**: passo 6, quatro `kill -TERM`, caso (a); passo 7, três, caso (a); 7b, nenhum; passo 9 parte A, nenhum; parte C, dois, caso (a); nenhum `kill -9`, nenhuma cópia travada. Teste 8: `kills []` em todos os resumos; os cortes foram reinícios do container (blocos 1 e 7) e recusa do driver por pouco disco no preparo (blocos 10 a 12), não `kill` nosso. No ensaio dos blocos o corte simulado matou só os processos python da ferramenta; o servidor parou com `stop`. Passos 0 a 5: o registro não fala de `kill` (**não verificado**) | `PROGRESSO.md`, registro de entregas |
| Jar reconstruído do zero | **cumprido** (o critério pede jar reconstruído do zero, não sha igual; `docs/09-plano-degrau-b.md:408`). **Build de 30/11 = origem do jar testado, não conferência:** `servidor/build.sh` no modo completo, clone de uma cópia local do Crucible `staging` (`build-final.log:1`), `checkout` do commit fixado em `servidor/UPSTREAM` (`67b53034`; `servidor/build.sh:87-90`), 37 patches de `servidor/patches` (`build-final.log:2`), `BUILD SUCCESSFUL`, 196 s; o `jar-final.jar` foi gravado 11 s depois do `build-final.log` (07:57:04 e 07:57:15 UTC, `ls --full-time`); sha256 `e96ae8ad…27c5`, o jar dos boots da parte C e do teste 8. Uma tentativa anterior falhou por rede (`build-final-403.log`: HTTP 403 ao baixar `launchwrapper-1.13.pom`). **Reconstrução independente de 05/12 (a primeira):** `servidor/build.sh --work <scratchpad>/build-zero-p9 --mods <mods de teste> --github-raw --sem-testes`, clone de `https://github.com/CrucibleMC/Crucible` (`build-zero.log:1`), mesmo `checkout`, 37 patches (`build-zero.log:2`), `BUILD SUCCESSFUL`, 324 s (`build-zero.log:238-240`); sha256 `6e9484182382b23b6e947a1b204333f5f98634d41f6e67f3b2f256ed73ae50a1`, **diferente** do `e96ae8ad…`. Causa (verificado, Python `zipfile` e `cmp`): os dois jars têm as mesmas 5 420 entradas de arquivo e 262 pastas; só `binpatches.pack.lzma` tem conteúdo diferente, e todos os `.class` têm CRC e tamanho iguais; descompactado, o `binpatches` difere só nos bytes 14 a 17 contando de 1 (offsets 13 a 16), que são o campo `archive_modtime` do cabeçalho pack200, ou seja a hora do build: 2026-11-30 07:56:52 UTC contra 2026-12-05 20:50:54 UTC. Além disso 313 entradas do zip têm só a data diferente. Ou seja: o jar não é igual bit a bit porque guarda a hora do build, mas as classes são as mesmas byte a byte. Isso também resolve a dúvida sobre a cópia local do Crucible usada em 30/11: o clone do GitHub deu as mesmas classes. `test.sh` no workspace novo (modo rápido, 7 scripts de recurso): "TODOS OS TESTES PASSARAM", `SAIDA=0` (`test-zero.log`, fim). O jar que vale continua sendo o testado, `e96ae8ad…`. Não verificado: reuso do cache de dependências do Gradle nos dois builds; o jar novo com o servidor ligado (não foi ligado); se `servidor/patches` é igual ao export de `18a46605` (`jar-final.info` aponta esse export; as classes iguais sugerem que sim) | `p9/build-final.log`; `p9/build-zero.log`; `p9/test-zero.log`; `p9/jar-final.info`; `p9/jar-zero.jar`; `servidor/build.sh:83-90`; `servidor/UPSTREAM` |
| `PROGRESSO.md` e `DIAGNOSTICO.md` atualizados | **cumprido no que cabe a este relatório**: `PROGRESSO.md` tem o teste 8 até o fim (registro 2026-12-02, `PROGRESSO.md:209`) e a decisão 55 (`PROGRESSO.md:148`); a marca do Degrau B como concluído na tabela de etapas e o registro do fechamento do passo 9 são feitos pelo coordenador no commit que fecha o passo. `DIAGNOSTICO.md`: o **D-83** está no §8f (`DIAGNOSTICO.md:617`), com a nota que corrige o "362 a 617" do D-82 para 455 a 617 entre jars e 412 a 621 no mesmo jar (`revisao-parteC.md:30`, M2) e o "só a primeira fase", e agora com o build do zero e as pausas de GC da leitura de heap. `paralelo.md` atualizado no fork (commits `811033fe`, `a69e4149` e `6a8cf123`, só doc; o último registra o build do zero e, no m-B, a pausa de GC da ferramenta). A cópia `servidor/src/docs/paralelo.md` deste repositório foi atualizada com o export do fork em `6a8cf123` (2026-12-05) | `DIAGNOSTICO.md:617`; `PROGRESSO.md:148,209`; fork `811033fe`, `a69e4149`, `6a8cf123`; `src/docs/paralelo.md:7,151,1203` (fork) |
| Relatório diz que o ganho em produção é perto de zero e o que liberar | este documento, §2 e §3 | — |
| Funil: qual veredito do passo 0 o segurou | este documento, §3 | D-64; `passo0-vereditos.md` §3.3 |

## 8. Próximos passos (ordem decidida)

1. Feito: teste 8 fechado (decisão 55), jar reconstruído do zero (§7), este relatório, D-83 no `DIAGNOSTICO.md` e
   `paralelo.md` atualizado no fork (`811033fe`, `a69e4149`, `6a8cf123`) e exportado para `servidor/src/docs/paralelo.md`;
   o resto vai para o §10.
2. **Migração para o Java 21** (decisão 51a, c): só muda o alvo de compilação e os testes; primeiro conferir a versão de
   bytecode que o RFB/FML e os transformadores aceitam e manter threads virtuais fora de `synchronized`. A troca dos pontos
   quentes do núcleo pelas APIs do Java 21 fica para depois do 1.0 (decisão 51d).
3. **Estudos** (decisão 51c): geração de chunks em paralelo e Moonrise/Starlight, um relatório só (decisões 43 e 44b).
4. **Degrau C** (decisão 51c; já autorizado pelo admin), desenhado com os dados da carga sintética e do perfil de produção já
   registrado (decisão 51b).
5. **Ligar em produção, mesmo em `sombra`, só com decisão do admin** depois deste relatório (plano §14.7; decisão 38g). Não
   haverá teste em produção antes do 1.0 final (decisão 51b).

## 9. Não verificado

- Duas threads rodando código de tile ao mesmo tempo no modpack (pendência 22g; D-79).
- Quantas regiões ficam elegíveis na produção (D-79, D-81).
- Alcance do m-A e do m-B na produção (threads de fora que passam por guarda de escrita): nas cópias de teste, 0 (`paralelo.md`
  §10.12).
- Por que as "fases sem conferência" dão 1, 2, 3 ou 4 conforme o boot (teste 8, §6.2) e 2 no P-2 do teste 7: que todas caem
  no motivo "fase criada há menos de 1 s" é dedução por exclusão, não leitura; a hora de cada incremento não sai em log.
- Quem pede o chunk (0,0) do alerta de visão (`PROGRESSO.md`, registro 2026-12-01).
- Kills nos passos 0 a 5 (o registro não fala; os passos 3 e 4 ligaram servidor, D-74, D-75).
- Se os builds de 30/11 e 05/12 reaproveitaram o cache de dependências do Gradle (só se sabe que o código veio de clone novo no
  commit fixado).
- Baú aberto por jogador humano (só bot).
- Causa das diferenças do mundo inteiro no P3 × O do jar final, entre elas o bloco (88,4,1743) do SitioC que só existe no O
  (`revisao-parteC.md:29`).
- Se o ruído de 6,9% entre boots do mesmo jar (teste 6) é do total ou da dimensão 0 (o D-82 não diz).
- Dose curta no jar final: as leituras (`fotos-main`) e os logs do boot principal se perderam; os números vêm de um log e da contagem offline
  (`revisao-parteC.md` M6).
- Percentuais do §3 (estimativas do levantamento do Folia, não medidos).
- Vazamento lento que só apareceria com uma JVM viva por 24 h (blocos não mostram; decisão 53d).
- JFR do teste 8: a leitura de GC cobriu todos os blocos (§6.3), mas a busca de pares tile+tile da 22g só os 7 blocos limpos
  (1 parcial, 2, 3, 4, 6, 9, 13): nos blocos 5, 7 e 8 ela não foi feita; o tick lento foi aberto só no bloco 8. Diferença de
  1 amostra entre a extração e a 22g nos blocos 1, 6 e 9 não reconciliada. O `p8-final.jfr` do bloco 1 tem 0 bytes (motivo
  não verificado); os 285 730 093 bytes do resumo são do `p8-parcial-02.jfr`.
- Build do zero: `servidor/patches` + `servidor/src` aplicados sobre o commit de `UPSTREAM` dão `src/main` idêntico ao do fork
  `18a46605` (verificado na revisão final de 2026-12-05; só o bit de execução de 10 `.bash` se perde na cópia do repositório). Como o jar
  novo se comporta com o servidor ligado (não foi ligado); o build não foi rodado duas vezes seguidas (a hora do build já
  explica toda a diferença vista).
- Teste 8, 22g: se duas threads de região rodaram tile ao mesmo tempo (o JFR não tem resolução); o custo por lote (~3 µs) e a
  causa de ~80% das fases terem uma só thread pegando lote são estimativa e hipótese; se o código do amostrador do jdk21u citado
  é o do JDK usado (`docs/pesquisa/22g-sobreposicao-tiles-jfr.md`).
- Teste 8, escritas de fora: que o carimbo dispara no jar em uso (contador sempre 0, sem injeção em boot); que o jar
  `e96ae8ad…` foi compilado do `18a46605` foi tirado do D-82, não refeito (só se conferiu que de `18a46605` ao HEAD do fork
  não mudou nada em `src/main/java`).
- Teste 8, tick lento: que o `JFR.start` é a causa (correlação 10/10, sem teste de controle); o custo exato do `hoshie
  regioes` (só limite superior de ~300 ms); se o autosave da produção trava ~4 s como no bloco 4 e por que só o bloco 4 relatou
  os ticks #12000 e #24000; o que a thread do servidor fazia antes da primeira amostra do JFR; se o admin roda `hoshie
  regioes` em produção e com o orçamento ligado (pergunta devolvida).
- Teste 8, tick lento (cont.): quantos pacotes se acumularam no tick #6433; as amostras "outro:?" dos ticks de `save-all`
  (não abertas uma a uma); o contador final de ticks lentos do vigia em cada bloco (não lido; os totais são relatórios mais
  avisos do limitador); se o evento `jdk.Deoptimization` registra o descarte por redefinição (nenhum às 22:53:27).
- Teste 8: por que o controle parou de mudar depois da h02 do bloco 1 com 276 minérios sobrando, e por que a energia NBT dele
  subiu 10 J entre o t0 e a h02 (a carga parou porque fundiu todo o minério; §6.6, ressalva 6).
- Teste 8: o que causou a média de tick alta no t0 (37,6 a 214,5 ms) além do tick lento; quem segurava o GC locker no
  bloco 5; pico de tick entre leituras no bloco 4 (o `find /` do revisor).

## 10. Pendências que passam para depois

Nenhuma bloqueia o fechamento do Degrau B; todas ficam registradas para a próxima etapa ou para quando o tema voltar.

1. **22g** (duas threads em código de tile ao mesmo tempo): segue aberta; o coordenador escolhe uma das 4 opções do relatório
   da 22g (§4.1; `docs/pesquisa/22g-sobreposicao-tiles-jfr.md`).
2. **Teste com fluxo contínuo de item**, quando entrar na fase uma classe que mova item: no teste 8 as quantidades ficaram
   paradas depois da h02 do bloco 1 (§6.6, ressalva 6; decisões 47 e 55b). Antes de liberar classe que segure trava, fechar o
   N2; antes de liberar classe que chegue nos métodos com código de terceiros antes das guardas, o m5 pede veredito
   (`paralelo.md` §0.7 e §10.11).
3. **Marcadores por região a cada tick** (plano §3 e §12.2): fora da primeira entrega (decisão 47; §4.3).
4. **Defeitos da ferramenta de teste** (§6.5): o detector de "exceção nossa" conta quadros das amostras de pilha do vigia
   (falso positivo do bloco 8); a conferência de visão é rígida (chunk (0,0)); os menores da ferramenta de blocos e da leitura
   de heap; ligar o JFR junto com a JVM nos próximos testes.
5. **Menores de concorrência aceitos** (§4.2): m-B (escrita de fora parada mais de 1 s dá violação falsa, com parada limpa; a
   pausa de 1030 ms da leitura de heap mostra que o gatilho existe), m-D e m-F; m-A (estreitar a dispensa de 1 s, não feito);
   M8 (conferência das fotos sem injeção em boot) e provar o carimbo de escrita de fora num boot (contador nunca visto subir).
6. **Menores das revisões** (§7): M1 a M10 da parte C; m2, m4, m5 e m6 da revisão final; m1, m2 e m4 da revisão do m-A;
   pendência 22 do `PROGRESSO.md`.
7. **Uma JVM viva por 24 h**, quando o ambiente permitir: blocos não mostram vazamento lento (decisão 53d).
8. **Causas em aberto do teste 8**: por que o controle parou com minério sobrando; quem pede o chunk (0,0); por que 1 a 4 fases
   sem conferência por boot; se o `JFR.start` causa o tick lento do t0 (§9).
9. **Opcional:** jar igual bit a bit entre builds exigiria fixar a hora gravada no `binpatches.pack.lzma`; o critério não pede
    (§7).
11. **Produção:** ligar, mesmo em `sombra`, só com decisão do admin (§8, item 5).
