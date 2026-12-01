# Relatório do Degrau B: fase paralela sincronizada com barreira (RASCUNHO)

> **Tema com risco de perder ou duplicar item, energia ou bloco.** Este relatório trata de código que tica blocos do mundo
> em várias threads ao mesmo tempo. Cada número traz a fonte; o que não tem fonte está marcado "não verificado".
>
> 2026-12-01 (rascunho; o teste 8 ainda roda). Plano: `docs/09-plano-degrau-b.md`. Doc do recurso no fork:
> `src/docs/paralelo.md`. Achados numerados: `DIAGNOSTICO.md` §8f (D-64 a D-82). Decisões: `PROGRESSO.md` 37 a 53.
> **Todo número de servidor abaixo é indicação de carga sintética (mundo de teste, mini-bases por comando, bots, cópia de
> `prepare-test-env.sh`), não medição de produção** (decisão 30; plano §12).

**Jar final:** `Hoshiestar-1.7.10-1.0.0-dev-server.jar`, sha256
`e96ae8adaa3a8e2f840e7a2c006475f081ec5313c68ea635757d0d77781527c5` (fork `18a46605`, build com JDK 8; código de produção
congelado em `faeeae17`: de `faeeae17` até `18a46605` só mudaram testes e a doc, `p9/revisao-parteC.md`). Os testes 1 a 5
completos foram feitos no jar `b300ec39…` (passos 7 e 7b, `paralelo.md` §11); no jar final rodou uma **dose curta** dos
testes 1 a 5 e os testes 6, 7 e 8 (D-82). Na dose curta, as leituras do driver (`fotos-main`), os logs e os `caso-*.json` do boot
principal se perderam (defeito da ferramenta, corrigido depois); os números vêm de `t15/b-main-1.log` (11 leituras) e da
contagem offline do mundo, e esse boot não foi refeito: prova mais fraca (`revisao-parteC.md` M6). Recurso desligado por padrão (`paralelo.ligado: false`).

**Resumo (5 linhas)**
1. A máquina funciona nos testes: até 4 lotes por tick em 1 a 4 threads de região; nada perdido nem duplicado (na onda 1 nenhum item se move dentro da fase).
2. Ganho em produção: **perto de zero**. Só 3 classes vanilla rodam na fase; no modpack 4 de 8 regiões e 132 de 512 tiles.
3. Ganho de máquina provado com espera artificial: ~79,5 ms em série vira 40,33 ms com 3 threads (teste 7, D-82).
4. Limites: a conferência das fotos dos invariantes fica cega 1 s após escrita de fora (decisão 48); JFR não mostrou 2 tiles ao mesmo tempo.
5. Teste 8 (24 h) em blocos no mesmo mundo: <<PREENCHER: horas somadas e veredito>>; às 11:20 UTC, 8,66 h de 24 (4,0 h do bloco 1 cortado, pela 53c; 4,66 h limpas).

**Em uma frase:** a fase paralela com barreira passou nos testes 1 a 5 e 7 (zero perda de item e de energia, zero violação
de tile, paradas limpas; limite: na onda 1 nenhum item se move dentro da fase), mas com só baú, baú de ender e mesa de
encantamento liberados ela não acelera a produção; para haver ganho é preciso liberar tiles de mod, entidades e tratar o que
derruba as regiões. <<PREENCHER: resultado do teste 8 (24 h) em uma oração>>.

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
- **Passos do plano §11:** 0 a 7 feitos e revisados; 7b (complemento) aprovado; 8 não feito (funil); 9 (este) em curso
  (`PROGRESSO.md`, registro de entregas 2026-11-26 a 2026-12-01).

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
  derruba, com 700-800 ms não).
- **m-D:** com duas threads de fora a hora anotada pode andar para trás; só vira violação falsa se uma ficar parada mais de
  1 s (mesma família do m-B; não reproduzido) (`rev-correcao-i1-t1.md` m-D).
- **m-F:** o modo `sombra_ordenada` tem a mesma foto **sem** dispensa: escrita de fora entre as duas fotos segue `ao_violar`
  (`rev-correcao-i1-t1.md` m-F; `paralelo.md` §6.4).
- **m-C (corrigido com custo):** as fases do primeiro segundo depois da criação da fase não comparam (`paralelo.md` §10.12).
- **M8:** nenhuma injeção em boot passou pela conferência das fotos; as violações injetadas foram pegas pela guarda do pedido
  delegado. Esse caminho só tem teste isolado (`revisao-parteC.md` M8).
- **Alcance:** nas cópias dos passos 6 a 7b as threads de fora só chegaram a guardas de evento e de pacote, que não anotam
  hora (`paralelo.md` §10.12). O contador de escritas de fora só existe desde `faeeae17`: deu 0 nas 99 leituras dos 15
  consoles em `paralelo` da parte C e nas 10 do ensaio (`revisao-parteC.md`) e em todas as leituras dos blocos 1 a 3 do teste 8
  (resumos). O contador **nunca foi visto subir em boot**, só nos testes isolados (`revisao-parteC.md`, "Não verificado").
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
| 2 | Conservação (itens e energia) | `b300ec39`, 7b, final, teste 8 | **PASSOU com o corte da decisão 47** (sem marcadores por região): itens dos tiles iguais à base em 27 mundos salvos (passo 7); livro-caixa do Mekanism igual em 16 leituras (7b) e em 17 leituras (final; na dose curta a prova é mais fraca, ver M6 no topo); inclusive depois de `stop` e religar. Desvios: o religar da ferramenta apaga o playerdata, então a conservação depois do religar vale para tiles e chão; itens no chão com o bot longe não observados; uma base de mod só como controle. Limite do plano: na onda 1 nenhum item se move dentro da fase | `paralelo.md` §11; decisão 46j; D-82 |
| 3 | Bordas e parada | `b300ec39`, 7b; paradas no final | **PASSOU**: `stop`, SIGTERM, SIGTERM com trabalhador preso, vigia com e sem script, recusa sem `parada`; região juntada em lote; baú aberto sai do lote e volta (~1 a 10 s); corte pelo orçamento entra e sai. Jogador humano: não testado | `paralelo.md` §11; decisão 46j; D-82 |
| 4 | Corrida e estresse (contadores em 0) | `b300ec39`; dose curta no final | **PASSOU**: 5 repetições com 1 a 4 threads; violações, pedidos delegados, portão, E/S de chunks em guarda, invariantes e lotes sujos sem causa = 0; nenhuma violação de tile da onda 1 | `paralelo.md` §11; decisão 46a; D-82 |
| 5 | Mutação (`injetar`) | `b300ec39`; final | **PASSOU**: os seis `injetar` detectados, parada limpa ou rebaixamento, mundo religa; no final, injeções feitas 162 a 445 s depois do boot, todas pegas | `paralelo.md` §11; D-82 |
| 6 | Sem regressão (desligado × jar anterior) | final × `c8125bf6` | **ACEITO COM DESVIO** (não "passou"): medianas final 8,918 / 8,972 / 8,946 ms contra anterior 8,450 / 8,751 / 9,030 ms, +2,3% no total, menor que a variação entre boots do mesmo jar (6,9%), e +3,4% na dimensão 0, onde o recurso roda (`revisao-parteC.md:30`). O D-82 não diz se o 6,9% foi medido no total ou na dimensão 0; por isso a comparação dos +3,4% com o ruído não está estabelecida (não verificado). Diferencial aproximado (decisão 49): entre jars 455 a 617 diferenças, mesmo jar 412 a 621 (recalculado pela revisão; o D-82 escreve "362 a 617", que mistura medidas, `revisao-parteC.md` M2). Uma única posição se separa certinho por jar: o bloco (199,1,144), id 862 nos 4 mundos do jar anterior e 1980 nos 3 do final; a chunk dele foi gerada durante a execução e é 1 das 784 posições que variam nos 7 mundos; a revisão concluiu que é ruído de geração de mundo (`revisao-parteC.md` M9). Desvio: 4 de 6 fotos calibradas passaram de 40 ticks (−45 a −56); o ruído deste mundo é ~8 vezes o da Etapa 2.5, então o diferencial só pegaria regressão grande. Baús de uma coluna da carga deram 39/33 no jar anterior e 38/34 ou 39/33 no final, soma 72 conservada (o mesmo ±1 aparece dentro do jar final): aceito como fase da fornalha, mas fere a letra do critério (i) do roteiro (M3 da parte C) | D-82; decisões 49 e 52; `revisao-parteC.md` M1, M2, M3, M9 |
| 7 | Ganho (meta de máquina) | final | **MEDIDO; meta cumprida** (40,33 ≤ 45 ms). Na carga do modpack: ganho nenhum | D-82; §2 acima |
| 8 | 24 h | final, em blocos | <<PREENCHER: veredito final do teste 8>> (às 11:20 UTC, 8,66 h de 24: 4,0 h do bloco 1 cortado, contado pela 53c, e 4,66 h em blocos limpos; ver §6) | resumos dos blocos; decisão 53 |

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
| 3 | 07:15:46 a 10:18:26 | **3,03 h** (3,0282) | limpo, tempo cumprido | TUDO PASSOU; continuidade contra o mundo parado do bloco 2; 0 alerta | 7 leituras; heap −5,4 MiB/h; tick 26 a 39 ms (`PROGRESSO.md`); 2/0 em cada leitura |
| 4 | <<PREENCHER: horário>> | <<PREENCHER>> | <<PREENCHER>> | <<PREENCHER>> | rodando às 11:20:55 UTC (`blocos-24h/progresso.txt`); aviso do revisor: um `find /` dele rodou 2 a 3 min em segundo plano durante este bloco; um pico de tick perto das 11:3x UTC teria provavelmente essa causa |
| <<PREENCHER: blocos seguintes>> | | | | | |
| **Total** | | **8,66 h de 24** às 11:20 UTC: 4,0 h do bloco 1 cortado (contado pela 53c) + 4,66 h em blocos limpos; <<PREENCHER: total final>> | | <<PREENCHER: veredito final>> | maior janela contínua até agora: 4,0 h (bloco 1, cortado); maior janela limpa: 3,03 h (bloco 3); <<PREENCHER: maior janela final>> |

Em todos os blocos até o 3 (resumos `provas-24h/resumo.txt`, `bloco-02/resumo.txt`, `bloco-03/resumo.txt`): jar
`e96ae8ad…27c5`, modo `paralelo`, 3 threads; 4 regiões elegíveis de 10 com tile, 4 lotes, 132 tiles em todo período; 0
exceção nossa; 0 crash, 0 deadlock nos thread dumps; contadores e "descontadas" em 0; livro-caixa do Mekanism 4,96E10 J em
todas as leituras; 2 358 itens nos tiles dos sítios; carga em série sem perda (carvão só cai por queima); threads da JVM 336 a
348 e fds 1 087 a 1 112 por período, estáveis dentro de cada bloco. Escritas de fora: 0 em todas as leituras.

**Alerta "visão no jogo não confere"** (bloco 2 e 2 de 3 boots do ensaio; não nos blocos 1 e 3): a região com 1 chunk é a
seção da origem (dim 0, x 0..255, z 0..255), com só o chunk (0,0), gerado e nunca povoado; algum código pede esse chunk, não
a visão de um bot. Quem pede: **não verificado** (não é o fork). A visão confere; a conferência da ferramenta é rígida demais.
Não muda o conjunto elegível (a região tem 0 tiles) nem as medições. Decisão do coordenador: não mexer na ferramenta durante a
cadeia (`PROGRESSO.md`, registro 2026-12-01 "causa do alerta").

**"Fases sem conferência" 1 ou 2 por leitura com escritas de fora 0:** o D-82 registra 1/0/0 e escreve "só a primeira fase
sem conferência", mas o m-C, no §10.12 e no §4.2 acima, diz "as fases do primeiro segundo" depois da criação da fase; as
duas descrições não batem e isso não foi conferido. A causa do "2" dos blocos 2 e 3 (e do P-2 do teste 7) **não foi verificada** (`revisao-parteC.md`, "Não
verificado"). Como "descontadas" ficou em 0, nenhuma diferença foi escondida nessas fases.

<<PREENCHER: leitura à mão da série `escritas_fora` de todos os blocos (decisão 48/52) e conclusão sobre JFR e heap no fim>>

## 7. Critério de pronto da §13, item a item

| Item | Situação | Fonte |
|---|---|---|
| Isolados verdes nos JDKs 8 e 21 | **cumprido**: `test.sh --completo` com mods, `SAIDA=0`, JDK 8 e 21; `TesteBytecodeFinal` com o dump do jar final 37 ok nos dois JDKs (o `--completo` usou o dump antigo do passo 7; o novo foi rodado à parte). Daqui em diante o JDK 8 sai do `test.sh` (decisão 51) | `p9/testsh-completo.log` (fim); `PROGRESSO.md` registro parte C; `revisao-parteC.md` |
| Revisões de concorrência sem achado importante aberto | **cumprido**: revisão final do conjunto (fable novo, sobre `27ea3d26`) reprovou com 1 importante (I1); correção `8773874f` aprovada por outro fable sem importante; `faeeae17` aprovada por outro fable sem importante (revisões só do diff, decisão 40b); julgamento da parte C (opus) aprovou com ressalvas, sem importante. Ficam menores: m-B, m-D e m-F da revisão da correção do I1; M1 a M10 da parte C; pendência 22; da revisão final, m2 (a 1ª ocorrência de cada guarda segura a thread de fora por milissegundos), m4 (dois itens da pendência 22c já corrigidos no código), m5 (`test.sh` sem `HOSHIE_LIBS`/`HOSHIE_PARALELO_DUMP` pula quatro testes só com aviso) e m6 (`TesteVigiaNucleo`, do recurso vigia, falha com a máquina ocupada); da revisão do m-A, m1 (duas garantias do aviso sem teste), m2 (log que falha gasta a vez do aviso) e m4 (item do resumo do driver não olha o religar; o veredito geral falha mesmo assim) | `rev-final-passo9.md` §1; `rev-correcao-i1-t1.md` §1; `rev-mA-t1.md` §1; `revisao-parteC.md` |
| Testes 1 a 6 e 8 passando para as 3 classes da onda 1 | **parcial**: 1 a 5 passaram; 6 **aceito com desvio**; 8 <<PREENCHER>> | §5 |
| Teste 7 medido e registrado | **cumprido** (meta de 45 ms fechou) | D-82 |
| Nenhum `kill` fora dos casos do `CLAUDE.md` | **cumprido no que está registrado**: passo 6, quatro `kill -TERM`, caso (a); passo 7, três, caso (a); 7b, nenhum; passo 9 parte A, nenhum; parte C, dois, caso (a); nenhum `kill -9`, nenhuma cópia travada. Teste 8: `kills []` em todos os resumos; os cortes foram reinícios do container, não `kill` nosso. No ensaio dos blocos o corte simulado matou só os processos python da ferramenta; o servidor parou com `stop`. Passos 0 a 5: o registro não fala de `kill` (**não verificado**) | `PROGRESSO.md`, registro de entregas |
| Jar reconstruído do zero | **cumprido**: `servidor/build.sh` no modo completo (não `--rapido`): clone novo numa pasta que não pode existir antes, a partir de uma cópia local do Crucible `staging` (`scratchpad/src/Crucible-staging`), com `checkout` do commit fixado em `servidor/UPSTREAM` (`67b53034`, presente na cópia local), `setupCrucible`, 37 patches exportados do fork `18a46605`, `BUILD SUCCESSFUL`, 196 s; sha256 do log = `e96ae8ad…27c5`. Uma tentativa anterior falhou por rede (`build-final-403.log`: HTTP 403 ao baixar `launchwrapper-1.13.pom`). Reuso do cache de dependências do Gradle: não verificado. O mesmo sha nos boots dos testes da parte C e do teste 8 | `p9/build-final.log`; `p9/jar-final.info`; `servidor/build.sh:5,83-90`; `servidor/UPSTREAM`; `revisao-parteC.md` |
| `PROGRESSO.md` e `DIAGNOSTICO.md` atualizados | **parcial**: `PROGRESSO.md` atualizado até o bloco 3; `DIAGNOSTICO.md` tem D-82 (testes 6 e 7) mas **nada do teste 8**; `paralelo.md` §0.7 e §10.11 ainda dizem "testes 6 a 8 pendentes nesta versão da doc". Ao atualizar, corrigir no D-82 o "362 a 617" (mistura medidas; o certo é 455 a 617 entre jars, `revisao-parteC.md` M2). <<PREENCHER: D-xx do teste 8 e atualização da doc>> | `DIAGNOSTICO.md` §8f; `servidor/src/docs/paralelo.md:143,1194` |
| Relatório diz que o ganho em produção é perto de zero e o que liberar | este documento, §2 e §3 | — |
| Funil: qual veredito do passo 0 o segurou | este documento, §3 | D-64; `passo0-vereditos.md` §3.3 |

## 8. Próximos passos (ordem decidida)

1. Fechar o teste 8 e este relatório; atualizar `DIAGNOSTICO.md` (com a correção do "362 a 617" do D-82, M2 da parte C) e
   `paralelo.md`.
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
- Causa das "fases sem conferência" = 2 nos blocos 2 e 3 e no P-2 do teste 7 (`revisao-parteC.md`).
- Quem pede o chunk (0,0) do alerta de visão (`PROGRESSO.md`, registro 2026-12-01).
- Kills nos passos 0 a 5 (o registro não fala; os passos 3 e 4 ligaram servidor, D-74, D-75).
- Se o build final reaproveitou o cache de dependências do Gradle (só se sabe que o código veio de clone novo no commit fixado).
- Baú aberto por jogador humano (só bot).
- Causa das diferenças do mundo inteiro no P3 × O do jar final, entre elas o bloco (88,4,1743) do SitioC que só existe no O
  (`revisao-parteC.md:29`).
- Se o ruído de 6,9% entre boots do mesmo jar (teste 6) é do total ou da dimensão 0 (o D-82 não diz).
- Por que o D-82 diz "só a primeira fase sem conferência" e o §10.12 diz "as fases do primeiro segundo".
- Dose curta no jar final: as leituras (`fotos-main`) e os logs do boot principal se perderam; os números vêm de um log e da contagem offline
  (`revisao-parteC.md` M6).
- Percentuais do §3 (estimativas do levantamento do Folia, não medidos).
- Vazamento lento que só apareceria com uma JVM viva por 24 h (blocos não mostram; decisão 53d).
- JFR das 24 h: gravado (bloco 1: 285 730 093 bytes, `provas-24h/resumo.txt`), não analisado.
- Autenticidade da cópia local do Crucible `67b53034` usada no build do zero (só se sabe que o commit está presente nela).
- Teste 8: <<PREENCHER: blocos 4 em diante, total, maior janela contínua, série de escritas de fora, veredito>>.
