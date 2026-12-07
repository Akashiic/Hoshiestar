# Plano do Degrau C: porta única de carga de chunk

> **Aviso de risco (bloco, entidade, item):** este plano mexe nos caminhos em que um chunk pode **sumir, voltar velho do
> disco, entrar duas vezes no mapa ou ser gravado pela metade**. Cinco pontos pesam mais:
> (1) pôr um chunk numa coordenada já ocupada troca o objeto sem aviso (§5);
> (2) um pedido aninhado da mesma coordenada roda a etapa 2 de novo e põe as entidades em dobro; e um pedido normal
> confundido com aninhado, ou um objeto descartado devolvido a quem pediu, perde bloco (§3.4, §3.5);
> (3) a falha de disco mais comum (disco cheio, erro de E/S) é engolida dentro de `RegionFile.write` e nunca chega a
> quem gravou: o dado novo some; e uma versão velha que falha **depois** de a nova entrar na fila faz o chunk voltar no
> tempo (§6);
> (4) um chunk que existe no disco e falha na leitura (ou dá qualquer erro na carga síncrona, que `safeLoadChunk` engole)
> vira chunk **gerado de novo**, que depois é gravado por cima do velho (§7);
> (5) uma porta que espera a thread principal sem as 3 exceções do Degrau B trava o servidor e a parada não salva; e
> uma volta "carrega ela mesma" que não passa de novo pelo portão do Degrau B carrega chunk com a fase rodando (§3.2, §3.3).
> O código de cada caso foi lido. **Nenhum efeito foi testado no servidor.** As regras corrigidas da §3 e da §6 foram
> testadas só em modelo (§23). Por isso cada passo que mexe nesses pontos tem teste de conservação de bloco e de entidade e
> revisão de concorrência própria.

Data: 2026-12-06. Etapa 3 da decisão 51. Pedido pela decisão 58f. **É só o plano:** nenhum código do Degrau C escrito,
nenhum servidor ligado, nada aberto em `config/` ou `plugins/`. Status: **aprovado** depois de duas rodadas
(`revisor` Opus e `revisor-concorrencia` Fable, 24 achados corrigidos; reconferência do Fable aprovou com 6 ressalvas
menores, também corrigidas, §23); **aguardando o "pode construir" do admin.**

## Resumo (5 linhas)

1. A porta é uma camada fina **por baixo** do agendador do Hodgepodge: chamadas `void` nos 4 caminhos de chunk e um
   controle em `VanillaChunkHashMap.add`, sem mudar a forma de nenhum método que os mods casam (R14).
2. A carga roda só na thread principal, com as 3 exceções do Degrau B (thread de E/S de chunks, quem segura o monitor do
   gerenciador de plugins, parada), valendo por thread; carga pedida por thread de região continua proibida. Proposta
   nova para o admin (A10): thread de fora que segura algum monitor (`synchronized`) também não entrega a carga (evita
   travar; `ReentrantLock` fica de fora, por custo).
3. Três modos, como no Degrau B: `contar` (só registra), `principal` (impõe "só a principal executa"), `corrigir` (não
   deixa chunk duplicado nem pedido aninhado rodar duas vezes); e um conserto próprio para a gravação que falha.
4. Passo 0 decide se o código novo nasce em Java 21 (pacote novo em bytecode 65, atrás de uma fachada em 52) ou em
   bytecode 52 como hoje. O desenho da porta não depende disso; muda só a ferramenta e os testes.
5. 12 passos (0 a 11). Cada recurso tem interruptor por mundo em `hoshiestar.yml`; desligado = comportamento original;
   núcleo de concorrência do Degrau B intocado (decisão 51d).

**Dados usados (decisão 51b):** o desenho usa os dados da carga sintética e do perfil de produção já registrado no
`DIAGNOSTICO.md` e em `docs/pesquisa/perfil-producao.md`. **Não haverá teste em produção antes do 1.0.** Todo número de
teste deste plano é indicação de carga sintética, não medição de produção.

## Mapa do pedido do admin

| Item do pedido | Onde está |
|---|---|
| 1. Passo 0: Java 21 nas classes `hoshiestar.*` (decisão 57: reobf moderno e exclusão), veredito "dá" ou "não dá" | §12 (desenho, os dois caminhos testados, critério, o que muda, desvio declarado na §12.5); passo 0 na §13; nota "dá / não dá" em cada passo |
| 2. Porta única nos 4 caminhos, por baixo do Hodgepodge, sem mudar a forma dos métodos | §2, §3, §5; passos 4 a 7 |
| 3. Conserto da gravação que falha, passo próprio | §6; passo 8 |
| 4. Pendências da §10 do `docs/10` que o C resolve | §16 (as 10, uma a uma, e as pendências 22, 29 a 32) |
| 5. Configuração por mundo: tamanho de região e ligado/desligado | §8; passo 3; pergunta A3 na §21 |
| 6. Não fechar a porta para a #11 nem para as #6 a #10 | §17; pergunta A6 na §21 (isolamento de crash) |
| 7. Modelo, esforço, quem escreve, quem revisa, testes, pronto, em cada passo | §13 (tabela e detalhe por passo); §14; §15 |
| 8. Riscos, o que fica fora, estimativa por passo | §18, §19, coluna "Tamanho" da §13 e §20 |

## Como ler

- **[V]** = conferido por mim neste plano, no fonte do fork ou por comando (lista na §22). **[V-pré]** = verificado no
  pré-desenho (`/srv/hoshie/investiga/plano-c-predesenho.md`) ou no estudo (`docs/12`), não refeito aqui. **[D]** =
  dedução de leitura, sem teste. **[NV]** = não verificado.
- Linhas do fork: workspace `/srv/hoshie/work/Crucible` (commit `ef3cc2f6`), árvores `eclipse/cauldron/src/main/java`
  e `src/main/java`. Siglas: **CPS** `ChunkProviderServer.java`, **CIP** `ChunkIOProvider.java`, **CW**
  `CraftWorld.java`, **ACL** `AnvilChunkLoader.java`, **RF** `RegionFile.java`, **VCHM**
  `thermos/wrapper/VanillaChunkHashMap.java`, **MS** `MinecraftServer.java`, **AE** `AsynchronousExecutor.java`.
  **R1 a R18** são os requisitos do `docs/12` §7; **Q1 a Q8** as perguntas do `docs/12` §8.1, respondidas pela decisão 58.
- **Bytes finais** = classes depois de todos os transformadores, do dump do boot `srv52` (mesmos 235 jars da `base-68`).

Termos:
- **Chunk:** pedaço do mundo de 16×16 blocos. **Mapa de chunks:** onde o servidor guarda os chunks carregados.
- **Publicar:** pôr o chunk no mapa. **Etapa 1:** ler do disco e montar o chunk (thread de E/S). **Etapa 2:** entidades,
  evento, mapa, `onChunkLoad` (thread principal).
- **Porta:** o código novo que todo caminho de entrada e saída de chunk chama. **Registro:** a tabela da porta com o
  estado de cada chunk em trânsito e a thread que o está carregando (**dono da carga**).
- **Pedido aninhado da mesma coordenada:** durante a carga do chunk X, algum código pede X de novo, antes de X entrar no
  mapa. **Pedido cruzado:** uma thread carrega X enquanto outra pede X.
- **Dreno:** ponto fixo do tick em que a thread principal executa as cargas pedidas por outras threads.
- **Fachada 52:** interface compilada em bytecode 52 (Java 8) que o código antigo chama; a implementação pode ser 65.
- **Escada (decisão 45):** o Opus escreve o código de concorrência; reprovado na revisão, refaz com esforço `high`;
  reprovado de novo, `xhigh`; só reprovado no `xhigh` o Fable assume a peça. O Fable não escreve fora disso.

## 1. Objetivo e limites

**Objetivo:** um só caminho controlado para o chunk entrar e sair do mapa, por mundo, que (a) sabe de toda entrada e
saída; (b) não deixa um chunk ser posto por cima de outro nem carregado duas vezes; (c) executa a carga numa thread
conhecida; (d) não perde a gravação que falha; e (e) deixa prontos os ganchos da geração em paralelo (issue #11). O
ganho de tempo no tick normal é pequeno: disco, carga, geração, luz e salvamento somam 2,90% do tick em produção
(`docs/12` §2.7, de `perfil-producao.md:325,330`). A porta vale pela segurança do mundo e por preparar a #11.

**Entra:**
- a porta nos 4 caminhos (§5) com o registro por chunk (tipo com os estados completos, uso de 3: carregando, pronto,
  descarregando; Q6);
- os 3 modos `contar`, `principal`, `corrigir` (§2.3);
- a saída do mapa só **registrada**, com os motivos de "pode descarregar?", sem mudar o fluxo (Q4a);
- o conserto da gravação que falha (§6), com interruptor próprio (`gravacao.ligado`);
- a política de erro de geração e de leitura (§7), com interruptor próprio (`leitura.ligado`, §11);
- configuração por mundo (§8);
- medição por `IWorldGenerator` e da cascata (R7) e a resposta a "quem pede o chunk (0,0)" (§16);
- ferramentas de teste só com `-D` (passo 2).

**Não entra:** geração em paralelo (issue #11); trocar ou desligar o agendador do Hodgepodge (Q5); mudar a luz (Q8,
R17); carga executada por thread de região (decisão 58a); descarga em etapas (Q4b); tamanho de seção diferente por mundo
sem decisão do admin (§8, pergunta A3); mudar `isPrimaryThread()`; copiar código do Moonrise (Q7: só a ideia, com
crédito); qualquer mudança no núcleo de concorrência do Degrau B (11 classes da lista `NUCLEO` em
`servidor/src/test/paralelo/mutacoes-nucleo.py:26` [V]); valores de `config/` e a SaveRelief (decisão 58e, ficam com o
admin); issues #6 a #10.

**Código de terceiros.** A porta passa por código de mod em vários pontos (Hodgepodge na leitura e na gravação, ChunkAPI,
DragonAPI, Bellow, NeoStates). A regra do Degrau B vale: cada injeção nos métodos tocados tem veredito do passo 1 e trava
por SHA-256 do jar; sem veredito, o modo `principal` e o `corrigir` não ligam (o `contar` liga, porque só observa).

## 2. Modelo de threads e fluxo da porta

### 2.1 Quem roda o quê hoje (não muda no Degrau C, salvo onde dito)

| Trabalho | Thread hoje | Fonte |
|---|---|---|
| Etapa 1 (ler disco, NBT, montar o chunk), com código de mod dentro (Hodgepodge, ChunkAPI) | "Chunk I/O Executor Thread-N" | CIP:18-33 [V]; mixins nos bytes finais [V-pré] |
| Etapa 2 da carga assíncrona | principal (`ChunkIOExecutor.tick`) | [V-pré] |
| Carga síncrona (etapas 1 e 2 juntas), `originalLoadChunk`, geração, população | **quem chamou** | CPS:174-215 [V]; AE:338-346 [V-pré] |
| `CW.loadChunk(x,z,false)`, `regenerateChunk` | quem chamou (plugin pode ser assíncrono; o fork não tem `AsyncCatcher.catchOp`) | CW:232-302 [V] |
| Gravação do chunk | "File IO Thread"; e a principal no `while (writeNextIO())` de `saveExtraData` | ACL:253-282, ACL:295-301 [V] |
| Saída do mapa (`unloadQueuedChunks`) | principal | CPS:511-590 [V-pré] |

### 2.2 Fluxo de um pedido do chunk X

```
qualquer thread pede X  (provideChunk, loadChunk, CW.loadChunk, originalLoadChunk direto, ramo null da CIP)
  guardas do Degrau B primeiro, como hoje (CPS:176 e CPS:311)                       [intocadas]
     thread de região com fase rodando -> pedido delegado do B (emergência, violação)
     thread de fora com fase rodando   -> portão do B (espera a fase acabar)
  Porta.entrada(mundo, X), só nos invólucros de forma livre                         [NOVO, com try/finally: CPS.loadChunk,
     (CPS.loadChunk, CW.loadChunk(x,z,false), dreno)                                 CW.loadChunk e o dreno; §5]
     X já no mapa                            -> devolve, como hoje
     X "carregando" com dono = esta thread   -> pedido aninhado (§3.4): NUNCA espera
     quem executa (§3.2, §3.3):
        principal                            -> executa aqui
        exceção (a), (b) ou (c)              -> executa aqui e conta (vale por thread)
        thread de fora que segura trava      -> executa aqui e conta (proposta A10)
        outra thread                         -> contar: executa aqui e conta "seria delegado"
                                                principal/corrigir: entrega ao dreno e espera (§3.3)
     carga síncrona: registro X "pedido", dono = esta thread; o finally do invólucro tira a entrada
     pedido assíncrono (runnable != null e chunk no disco, CPS:192-195): NÃO registra nada
  começo do corpo: callStage2 (depois do teste de null) ou originalLoadChunk          [NOVO, void]
     X "pedido" com dono = esta thread       -> é o mesmo pedido continuando: X passa a "carregando"
     sem entrada, vindo do tick assíncrono   -> callStage2 cria a entrada já "carregando" (try/finally próprio)
     sem entrada, mod chama originalLoadChunk direto -> entrada "carregando" marcada "sem finally": só conta (§3.4)
     X "carregando" com outro dono           -> pedido cruzado (§3.5)
  carga original: etapa 1/2, geração, população                                      [corpo original, sem mudança de forma]
  "vai publicar" logo antes de pôr no mapa: a coordenada já tem outro objeto? (§5)   [NOVO, void]
  VCHM.add: segundo controle (pega fachada e reflexão)                               [NOVO, void]
  "pronto": X sai do registro (agora está no mapa)                                   [NOVO, void]
  CPS.loadChunk, logo depois de CPS:199: ponto de troca (no corrigir, devolve o objeto do mapa, §3.5) [NOVO]
saída: unloadQueuedChunks -> "descarregando" / "fora", com o motivo, sem mudar o fluxo (Q4a)
```

### 2.3 Modos (mesma ideia dos três modos do Degrau B)

| Modo | O que muda no jogo | Para que serve |
|---|---|---|
| `contar` (padrão com `porta.ligado: true`) | nada. A porta registra estados, conta pedido aninhado, cruzado, publicação por cima, carga fora da principal ("seria delegado"), e guarda a pilha de amostra | medir na carga sintética antes de impor qualquer regra; responde "quem pede o chunk (0,0)" |
| `principal` | thread que não é a principal nem exceção entrega a carga ao dreno e espera (§3.3) | impõe a decisão 58a |
| `corrigir` | `principal` + o pedido aninhado não roda a etapa 2 de novo, e a publicação por cima é recusada onde a forma do método deixa (§3.4, §5) | impõe a Q3 ("corrigir com teste próprio de conservação") |

Em execução, `hoshie porta modo <m>` só vai para modo mais seguro de desfazer (`corrigir` → `principal` → `contar`).

## 3. Regras da porta

### 3.1 Requisitos do estudo e onde cada um está

| R | Onde neste plano | R | Onde |
|---|---|---|---|
| R1 publicação única | §5, passos 5 e 7 | R10 `chunkExists` | §3.6, §4, passo 7 |
| R2 saída registrada | §5 (caminho 4), passo 5 | R11 callbacks | §3.6 |
| R3 etapa 2 e ramo `null` | §5 (caminho 2) | R12 `ChunkDataEvent.Load` e `onChunkLoad` uma vez | §3.6, passo 7 |
| R4 registro com estados | §4, passo 4 | R13 nada em `readChunkFromNBT`/`writeChunkToNBT` | §5, teste de bytecode do passo 5 |
| R5 contexto de geração | §17, passo 10 | R14 forma dos métodos | §5, teste de bytecode do passo 5 |
| R6 reentrada e aninhado | §3.4 | R15 nomes de `loadChunk`/`provideChunk` | §5 |
| R7 medição | passo 10 | R16 por baixo do Hodgepodge | §5, §9 |
| R8 pedido de qualquer thread, 3 exceções | §3.2, §3.3 | R17 luz intocada | §1, §19 |
| R9 ler só por `loadChunk__Async`/`chunkExists` | §6, §7 | R18 regras do projeto | §9, §11 |

### 3.2 Quem executa (decisão 58a) e as 3 exceções

A carga roda na thread principal. Três exceções rodam onde chegaram, sem esperar a principal, e são contadas. **Cada
exceção vale pela thread, não pela coordenada** (ressalva 31e): qualquer pedido vindo dessa thread passa, seja qual for o
chunk.

| Exceção | Como reconhecer | Por que não pode esperar |
|---|---|---|
| (a) thread de E/S de chunks | nome com prefixo `"Chunk I/O Executor Thread"` (CIP:84; o Degrau B usa o mesmo teste, `FaseParalela.java:112`) [V-pré] | a principal pode estar parada esperando a etapa 1 dessa mesma thread (AE:122-138): as duas travariam (`docs/12` R8a, reproduzido em modelo) |
| (b) thread que segura o monitor do `SimplePluginManager` | `Thread.holdsLock(gerenciador)` (o B faz igual, `Barreira.java:824`) [V-pré] | a principal precisa desse monitor para o `ChunkLoadEvent` (`SimplePluginManager.java:482-496`) |
| (c) parada | bandeira "parada em curso", levantada por linha nova **em todo lugar onde a regra de parada do B começa**: no começo de `stopServer`, junto dos ganchos que já existem (MS:566-587 [V]), e no caminho do script de reinício do Spigot, que o vigia chama antes de expulsar os jogadores (`org/spigotmc/RestartCommand.java:27`, onde o B chama `antesDeReiniciar`; commit `0a442f23`, achado I1 da revisão do passo 6) [V]. Tudo **fora** do núcleo do B | com a principal presa, a parada vem de outra thread; esperar a principal impediria salvar |

Com a bandeira (c) levantada, nenhum pedido novo espera, e quem já esperava no dreno **sem a principal ter começado o
pedido dele** acorda e volta ao caminho de hoje **passando de novo pela guarda do Degrau B** (§3.3). Quem já teve o pedido
começado pela principal espera o fim (a carga está pela metade na principal).

**Proposta A10: thread de fora que segura trava não entrega a carga** (achado da revisão de concorrência). Caso que
trava: uma tarefa de plugin segura a trava L dela e pede X; a principal começa X e um ouvinte (`ChunkLoadEvent` em CIP:58,
`ChunkDataEvent.Load` em CIP:44 [V]) quer L. A principal fica presa em L e a tarefa fica esperando a principal. Hoje isso
não trava, porque a tarefa carrega sozinha e a trava é reentrante. A exceção (b) só cobre um monitor conhecido. Regra
proposta: antes de entregar, a thread de fora pergunta ao `ThreadMXBean` se segura algum **monitor** (`synchronized`):
`getThreadInfo(long[], true, false)` (assinatura conferida por `javap` no JDK 8 e no 21 [V]); se segura, carrega ela
mesma, como hoje (pela guarda do B), e conta. Isto **alarga** a exceção (b) da decisão 58a; por isso é pergunta ao admin
(A10, §21).
- **Custo medido (modelo, JDK 21, uma máquina de 4 núcleos):** só monitores, cerca de 56 a 72 µs por consulta, com o heap
  vazio e com 3,2 GB cheios. Pedindo também os sincronizadores (`true, true`, que mostraria `ReentrantLock`), a JVM
  percorre o heap inteiro: **1,5 s por consulta com 3,2 GB** (359 µs com o heap vazio) (`CustoMX.java`, §23). Isso pararia
  o servidor a cada pedido de fora. Por isso a regra só olha monitores. O custo da consulta num servidor com muitas
  threads (ela pode precisar de um ponto seguro da JVM) não foi medido [NV]: o passo 6 mede.
- **O que fica sem cobertura:** `ReentrantLock`, trava de leitura e escrita, semáforo, espera por condição. Com uma delas,
  o caso que trava continua possível (no modelo, cenário 1b, travou: risco 15).

**Exceção registrada: órfã provável carrega fora da principal** (admin, 2026-12-07; item 6 do relato do passo 4).
Um pedido que a porta reconhece como órfã provável (corpo "sem finally" com a pilha da thread vazia) carrega na própria
thread que pediu, como hoje, e conta. Não cria espera nova e a thread acabou de passar pela guarda do B (CPS:176). No
caminho de `CW.loadChunk`, órfã, recuo, boot, `contar` e parada também carregam sem a guarda do B, como hoje; o passo 6
decide se o invólucro de CW chama a guarda sempre.

**Diferença do Degrau B [V-pré]:** no B essas exceções só valem com a fase rodando (`Barreira.portao` devolve "direto"
fora de `RODANDO`, `Barreira.java:817-818`). Na porta elas valem **sempre** que o modo for `principal` ou `corrigir`.

**Mecanismo próprio, não a `Barreira` (recomendação).** A `Barreira` está na lista `NUCLEO` e a decisão 51d não deixa
mudá-la sem motivo. Ela também só atende pedidos durante a fase. A porta usa um mecanismo próprio e pequeno (fila de
pedidos e dreno), e reaproveita do B só **o teste de identidade** das exceções (a) e (b), copiando a regra, sem chamar nem
mudar a classe. Pergunta A2 na §21.

### 3.3 Thread de fora pedindo carga (modos `principal` e `corrigir`)

- A thread entrega o pedido à fila do mundo e espera em fatias de `porta.aviso_espera_ms`. A cada fatia vencida, vai ao
  log a pilha dela e a da principal.
- **Posse atômica do pedido.** O pedido tem um estado só, trocado por comparação atômica: `na fila` → `em execução`
  (a principal pegou) ou `na fila` → `desistiu` (a thread de fora saiu). Só um dos dois vence. Sem isso, a thread desiste
  enquanto a principal começa e o chunk é carregado e publicado duas vezes (modelo do revisor, §23).
- **Dreno:** a principal executa a fila em pontos fixos do tick, sempre com a fase do Degrau B fechada: no começo do
  tick (perto de MS:871) e no fim (perto de MS:954) [linhas V; ponto exato decidido no passo 6]. Com a fase rodando a
  principal está na barreira e não drena; quem chegou antes da fase só espera mais.
- **Prazo, só antes de a principal começar (recomendação):** vencido `porta.prazo_ms` com o pedido ainda `na fila`, a
  thread desiste e volta ao comportamento de hoje, com contador e pilha. Motivo: se a principal estiver esperando essa
  thread por outro caminho (`Future.get`), esperar sem fim trava o servidor. **Depois que a principal começou**, a thread
  espera o fim, sem prazo de desistência (só as fatias com pilhas): desistir aí carregaria o chunk duas vezes. O caso que
  travaria nessa espera (a thread segura uma trava que a carga quer) é o da proposta A10 (§3.2). Resíduo: trava que a
  regra não vê (`ReentrantLock`, `ReentrantReadWriteLock`, semáforo, espera por condição) ainda pode travar; a fatia vencida com a principal `BLOCKED`/`WAITING` numa trava cujo dono é a thread que espera
  (`ThreadInfo.getLockOwnerId` [V]) vai ao log como trava provável, com as duas pilhas. Saída proposta pela reconferência: na fatia vencida,
  se o `ThreadMXBean.getThreadInfo(id)` mostra que a principal está presa numa trava cujo dono é esta thread, ela **sai
  com erro, sem carregar**; ao desfazer a pilha solta a trava e a principal termina (1 carga, ninguém preso). Cobre
  monitor e `ReentrantLock` liberado em `try/finally`; não cobre semáforo, condição nem `Future.get`. Custo: o plugin
  recebe um erro no lugar do chunk (opção (v) da A10; modelo `HSaida`, §23). Sem ela: risco 15 da §18.
- **Toda volta ao "carrega ela mesma" passa de novo pela guarda do Degrau B.** Vale para o prazo, a bandeira (c), o
  rebaixamento de modo e a regra A10. A thread já passou pela guarda com a fase fechada, mas a fase pode ter aberto
  enquanto ela esperava (o portão do B só segura a entrada, `Barreira.java:809-810` [V]). Nos caminhos de CPS a thread
  volta pelo começo de `CPS.loadChunk`/`provideChunk`, cuja primeira linha é a guarda do B (CPS:176, CPS:311 [V]), com
  uma marca por thread para a porta não a pôr na fila de novo. `CW.loadChunk(x,z,false)` não tem guarda do B (nenhuma
  linha `hoshiestar` em `CraftWorld.java` [V]); ali a volta chama a mesma guarda pública que CPS:176 chama
  (`GanchosAdiados.naoDescarregar`, `GanchosAdiados.java:356` [V], fora da lista `NUCLEO`), sem mudar código do B. Com a
  fase fechada essa guarda **anota a hora da escrita de fora** (`GanchosAdiados.java:357-358` [V]; é a hora que a dispensa
  de 1 s do m-B usa, `docs/10` §4.2), por isso a volta de CW também precisa passar por ela, e não só por um teste de "fase
  aberta?". Com a fase rodando ela segue por `GanchosParalelo.cargaChunk` (`GanchosParalelo.java:641` [V]) →
  `ParaleloJogo.guarda` (`ParaleloJogo.java:195-198` [V]) → `FaseParalela.guarda`, que leva a thread de fora ao portão
  (`FaseParalela.java:695` [V]); o trecho de `FaseParalela.guarda` entre a entrada e o portão não foi lido [D]. O que a
  guarda devolve para thread de fora e a forma exata da chamada: passo 6, com o `revisor-concorrencia`. Assim a carga de
  fora nunca roda com a fase aberta (modelo, §23).
- **Toda volta olha o mapa de novo antes de carregar** (admin, 2026-12-07; achado importante da rodada 2 da revisão do
  passo 4). Vale em qualquer caminho (CPS e `CW.loadChunk`) e para toda volta: prazo, bandeira (c), rebaixamento, regra
  A10 e trava. Enquanto a thread de fora esperava, a principal pode ter carregado o mesmo chunk por conta própria; se a
  volta carregar sem olhar, o `callStage2` publica um segundo objeto por cima (`ChunkIOProvider.java:46` põe no mapa sem
  conferir e chama `onChunkLoad` de novo): bloco perdido e entidade em dobro. Se o chunk já está no mapa, a volta usa
  esse objeto e não carrega. Nos caminhos de CPS isso sai de graça ao voltar pelo começo de `CPS.loadChunk`/`provideChunk`;
  em `CW.loadChunk` a volta precisa olhar o mapa de forma explícita. O núcleo do passo 4 devolve à volta "refaça do
  começo" (ou o contrato obriga quem chama a reler o mapa), com o mundo falso fazendo igual, um teste e uma mutação.
- **Custo para a principal (corrigido):** se a principal espera a própria thread de fora (`Future.get`), ela fica parada
  até o prazo a cada pedido dessa thread. Isso **é pior que hoje** (hoje a thread carrega na hora; no modelo, com prazo de
  400 ms, a principal ficou parada 405 ms, §23). Mitigação: depois de um prazo vencido, a thread fica marcada por
  `porta.recuo_s` (proposta: 60 s); nesse tempo os pedidos dela não esperam (carregam como hoje, pela guarda do B, e
  contam). O teste do passo 6 mede a parada da principal por pedido, não só "não trava". Valor do prazo: passo 6, com os
  números do `contar`. No Degrau B o prazo nunca libera; aqui libera só antes do começo e só pela guarda do B.
- **Antes do primeiro tick não há dreno.** Até o fim do primeiro tick, os modos `principal` e `corrigir` tratam o pedido
  de thread de fora como `contar` (ela carrega sozinha, como hoje, e conta). Sem isso, cada pedido de fora no boot
  esperaria o prazo inteiro.
- Pedido já entregue e ainda não começado pode ser cancelado (como `dropQueuedChunkLoad`, só pedido assíncrono: o síncrono não é largado, decisão 66c); pedido em execução não.
- **Rebaixar o modo** (comando ou 3 erros, §10) com pedidos na fila: os que estão `na fila` são acordados (passam a
  `desistiu`) e seguem o caminho de hoje pela guarda do B; os `em execução` terminam na principal. O modo efetivo de cada
  mundo é lido de um campo `volatile`.
  **Ressalva (decisão 66d, revisão da rodada 3 do passo 4):** se duas threads esperam o **mesmo** chunk e a parada ou o
  rebaixamento acordam as duas juntas, as duas podem carregá-lo (duas publicações, risco de bloco perdido). O passo 6
  fecha isso **antes de ligar o modo `principal`**: no rebaixamento a principal segue drenando em vez de acordar a fila,
  ou só a primeira thread de cada coordenada volta e as outras relêem o mapa depois dela; com teste de mesma coordenada.

### 3.4 Pedido aninhado da mesma coordenada (R6)

- **Detecção (corrigida na revisão):** X está **"carregando"** e o dono é a própria thread. "Pedido" não conta: é o
  mesmo pedido a caminho do corpo. A entrada nasce assim (fluxo da §2.2):
  - o invólucro de forma livre (`CPS.loadChunk`, `CW.loadChunk(x,z,false)`, dreno) registra X como **"pedido"** só na
    carga síncrona, dentro de um `try/finally` dele que tira a entrada na saída, normal ou por exceção, **só se ainda for a sua** (remoção condicional, `reg.remove(x, minha)`, como no modelo `HOrfa2`). X já "pedido" por outro dono: é pedido cruzado (§3.5), não aninhado. `CW.loadChunk(x,z,false)` chama `safeLoadChunk` direto (CW:291 [V]), sem `callStage2` nem `originalLoadChunk`: o começo do corpo nesse caminho é o próprio invólucro, que marca "carregando" antes de `safeLoadChunk` (ponto exato no passo 5). O pedido
    assíncrono (`runnable != null` com o chunk no disco) não registra nada: a entrada dele nasce na etapa 2;
  - o começo do corpo (`callStage2` depois do teste de `null`, ou `originalLoadChunk`) passa X de "pedido" a
    "carregando". O ramo `null` da CIP (CIP:37-40) não marca nada antes de chamar `originalLoadChunk`;
  - `callStage2` chamado pelo tick assíncrono, sem entrada, cria a entrada já "carregando" com `try/finally` próprio
    (a CIP tem forma livre);
  - `originalLoadChunk` chamado direto por mod, sem invólucro, cria a entrada "carregando" marcada **"sem finally"**.
    Um pedido que pareça aninhado contra essa entrada **só conta, em todo modo** (pode ser órfã: não há `try/finally`
    ali, R14). Uma entrada "sem finally" encontrada por um pedido novo da mesma thread fora de qualquer corpo é trocada
    pela nova, com contador "órfã provável".
  Com isso os caminhos normais deixam de parecer aninhados: `CPS.loadChunk` → `originalLoadChunk` (CPS:204);
  `CPS.loadChunk` → `syncChunkLoad` → `callStage2` (CPS:199); ramo `null` → `originalLoadChunk`; pedido assíncrono e logo
  um `provideChunk(X)` síncrono no mesmo tick. E a entrada órfã de uma exceção apanhada por um plugin some no `finally`, na
  própria thread, antes do próximo pedido (modelo `HOrfa2`, §23). Pontos de checagem do aninhado: começo de
  `CPS.loadChunk` (depois da guarda do B, antes de `syncChunkLoad`), começo do corpo em `callStage2` e em
  `originalLoadChunk`. Assim o pedido nunca chega a `skipQueue`/`task.get()`.
  - Janela que sobra [D]: entre o "pedido" e o começo do corpo roda código de mod na etapa 1 da carga síncrona (Hodgepodge,
    ChunkAPI). Se esse código pedisse X, a porta o tomaria pelo próprio pedido continuando; a publicação dupla que viria
    depois é pega no "vai publicar" (§5). O passo 1 conferiu: nenhum pedido direto de chunk na etapa 1 (Hodgepodge
    `loadInFlight`/`findUnwritten` só mexe em mapas; os handlers do ChunkAPI só montam o chunk) [V]; pelos gerentes de
    dados do ChunkAPI [NV]. O agendador de geração do Hodgepodge pede chunk no tick do `PlayerManager`, não na etapa 1.
- **Regra que vale em todo modo** (ressalva 31e): o pedido aninhado **nunca espera o próprio estado**. A thread esperaria
  a si mesma.
- **Pendência (admin, 2026-12-07; I5 do contrato do passo 4):** um aninhado verdadeiro dentro de um corpo "sem finally"
  com a pilha vazia (Galacticraft `BlockVec3.getTileEntityForce` chamando `originalLoadChunk` direto) é visto como órfã
  provável. Na rodada 1 ele entregava e esperava a principal até o prazo (717 ms na sonda do revisor): não trava (espera
  a principal, não a si mesma), mas fere "aninhado nunca espera". Desde a rodada 2 ele carrega na própria thread (exceção
  da órfã, §3.2), mas segue contado como órfã e não como aninhado, e o caso da marca de cruzado (sonda V2) ainda o
  esconde. Fica como pendência; o passo 6 mede no modpack se o caso acontece.
- **Regra geral da opção (b) (corrigida na revisão):** o erro é uma classe nossa que estende `Error`, não `Exception`.
  Motivo: o pedido aninhado da etapa 2 nasce dentro do `readFromNBT` de entidade ou de tile, e `EntityList.java:175` e
  `TileEntity.java:134` têm `catch (Exception)` que registra "has thrown an exception during loading" e **anula a
  entidade ou o tile** [V]. Um `Exception` ali sumiria com a entidade em silêncio, e o chunk seria gravado sem ela. Na
  entidade o `Error` não basta: `Entity.readFromNBT` apanha `Throwable` e relança como `ReportedException`
  (`Entity.java:1749-1754`), que `EntityList.java:175` engole; e `Entity.java:1660` engole qualquer `Throwable` de
  `IExtendedEntityProperties.loadNBTData`. Nesses casos só a marca conferida no "vai publicar" protege [V, passo 1].
  Ainda pode haver `catch (Throwable)` no caminho (o `fireEvent` do Bukkit, `SimplePluginManager.java:523` [V]; código
  de mod). Por isso a porta **marca** a entrada de X quando lança o erro, e o "vai publicar" de X confere a marca: se a
  carga chegou até ali com a marca, alguém engoliu o erro, e o "vai publicar" lança de novo, antes de X entrar no mapa.
  Em `callStage2` nada apanha esse segundo erro (AE:169-201 só tem `finally` [V]); o chunk não entra no mapa e a versão
  do disco fica intacta. O `EventBus.post` do Forge registra e relança (`EventBus.java:169-173`, cópia `cauldron` [V]).
  Lista do passo 1 (bytes finais [V]): engolem `Entity.java:1660` (`Throwable`), `EntityList.java:164/175` e
  `TileEntity.java:119/134` (`Exception`), CPS:375 (`Exception`) e `SimplePluginManager.java:523` (`Throwable`, só
  eventos Bukkit, que no caminho de carga saem depois da publicação); convertem `Entity.java:1749` (`Throwable` →
  `ReportedException`); relançam `EventBus.java:169-173/187-190` e CPS:248-256 (só a faixa de CPS:246);
  `ACL.loadEntities`, `ACL.loadChunk`, `CIP.callStage2` e `AE.finish` não apanham. Código de mod [NV]. O passo 5 refaz a
  lista com as pilhas reais que o `contar` registrar.
- **Só essa regra vale em todo modo.** No `contar`, o pedido aninhado segue como hoje: a etapa 2 roda de novo (é o furo
  que se quer medir). Só o `corrigir` impede.
- **No `corrigir`**, o que devolver depende de onde está a carga. Pergunta A1 na §21:

| Onde está a carga de X | Objeto já existe? | Opções | Recomendação |
|---|---|---|---|
| etapa 2 (`callStage2`), na carga assíncrona ou na síncrona pelo `ChunkIOExecutor.syncChunkLoad` (CPS:199) | sim: o parâmetro `chunk` [V-pré] | (a) devolver o objeto em construção; (b) erro com pilha. Não há `catch` em volta de `callStage2` em AE:169-200 [V], mas o pedido nasce dentro de `loadEntities`, onde `EntityList.java:175` e `TileEntity.java:134` engolem `Exception` [V]: por isso o erro é um `Error` e o "vai publicar" confere a marca (regra acima) | **(a)**, só depois do teste de conservação de entidade do passo 7. Risco a testar: entidade criada nesse chunk antes de `onChunkLoad` pode entrar duas vezes na lista do mundo [D]. Se o teste falhar, (b) |
| carga síncrona por `safeLoadChunk` (CPS:347-379; chamada em CPS:233 dentro de `originalLoadChunk` e em CW:291 por `CW.loadChunk(x,z,false)`) | só dentro do ACL: `ACL.loadChunk` monta o chunk e roda `loadEntities` e o `ChunkDataEvent.Load` antes de devolver (ACL:85-97) [V] | (a) devolver o objeto, registrado por um gancho `void` em `ACL.loadChunk` logo depois de ACL:91 (bytes finais só com código do fork, sem tabela de exceções [V, passo 1]); (c) seguir como hoje e contar. **(b) é proibida aqui:** um `Exception` é engolido em CPS:375-378 (devolve `null` e o chunk vira geração por cima do salvo, o contrário da 58d); um `Error` não é apanhado ali nem em `originalLoadChunk` (a faixa 152-168 só cobre CPS:246) e derruba o servidor pelo chamador [V, passo 1] | **(a)** (forma livre confirmada no passo 1) |
| geração (`originalLoadChunk`, antes de o terreno voltar) | **não**: `chunk` só recebe valor em CPS:246 [V] | (b) erro com pilha; (c) seguir como hoje e contar; chunk vazio | **(b)**: o erro (`Error`) sobe pelo caminho que já existe para erro de geração (CPS:248-256 [V]: relatório de crash e parada, que salva). Se um gerador de mod o engolir, o "vai publicar" antes de CPS:262 lança de novo (uma chamada `void` pode lançar sem mudar a forma). O chunk nunca entrou no mapa, nada se perde. Só vale contra entrada "com finally"; contra entrada "sem finally", (c). **Chunk vazio fica recusado:** o que for escrito nele some (perda de bloco). Mesma lógica da §7 |

### 3.5 Pedido cruzado

Com o modo `principal`, uma thread comum não carrega mais sozinha, então o cruzamento só acontece com as exceções (a),
(b), (c), a regra A10 ou depois do prazo da §3.3.
- **Nenhuma thread espera a carga de outra** (recomendação): nem a principal, nem as threads das exceções, nem a que
  voltou ao caminho de hoje pelo prazo, pela bandeira ou pela A10. A outra pode estar esperando quem pediu (padrão
  `callSync` do Skript, `docs/09` §3). Quem pede segue como hoje e conta. A única espera da porta é a da thread de fora
  pela principal (§3.3).
- **No `corrigir`, quem publica por último não publica (corrigido na revisão).** `callStage2` é `void` (CIP:36 [V]): não
  devolve nada a ninguém. Quem recebe o objeto da etapa 1 é o chamador do `AsynchronousExecutor` (AE:166 e AE:343-345 [V])
  e, na carga síncrona, `CPS.loadChunk`, que o guarda em CPS:199 e o devolve em CPS:214 [V]. Por isso o conserto tem duas
  partes:
  1. em `callStage2`, coordenada já ocupada por outro objeto no começo (item (i) da §5) ou logo antes de CIP:46 (item
     (iii)): não publica, não chama `onChunkLoad`, marca "descartado" e sai;
  2. em `CPS.loadChunk`, logo depois de CPS:199, um **ponto de troca**: se o objeto que voltou não é o do mapa, devolve o
     do mapa. `CPS.loadChunk` tem forma livre (bytes finais do `srv52` só com código do fork, `javap` [V]) e é o único
     chamador de `ChunkIOExecutor.syncChunkLoad` no fork (grep [V]). Na carga assíncrona ninguém recebe o objeto:
     `callStage3` só roda o `Runnable` (CIP:79-80 [V]).
  O passo 1 não achou outro chamador de `syncChunkLoad` nem de `getSkipQueue` nos mods (238 jars, jars aninhados
  incluídos) [V]; plugins [NV]. Por segurança, o descarte só vale quando o pedido passou pelo ponto de troca (marca por
  thread posta antes de CPS:199); no resto, só conta. Em `originalLoadChunk` não dá (não se pode trocar a variável do
  chunk, R14): só conta. O objeto descartado já recebeu `loadEntities` e o `ChunkDataEvent.Load` se a ocupação só
  apareceu no item (iii): conta como R12 violado, com pilha. O teste do passo 7 confere, em cada caminho, que **o objeto
  devolvido a quem pediu é o do mapa**. Pergunta A2 na §21.
- `regenerateChunk` chamado por thread de fora segue a mesma regra de "quem executa" (§3.2, §3.3): ele gera e publica.

### 3.6 Ressalvas da reconferência de concorrência (pendência 31e), acertadas

1. **Exceção (a) do R8 vale por thread, não por coordenada.** Escrito na §3.2.
2. **No R6, só "não esperar a si mesma" vale em qualquer opção.** A opção "só contar" (modo `contar`) deixa a etapa 2
   rodar de novo. Escrito na §3.4.
3. **R10 a R12 "só na principal" precisam das exceções (b) e (c).** Texto que este plano usa: `chunkExists`, os
   callbacks (R11), o `ChunkDataEvent.Load` e o `onChunkLoad` (R12) rodam **na thread que executa a carga: a principal,
   salvo as exceções (a), (b) e (c) do R8** (e, se o admin aceitar a A10, a thread de fora que segura trava). A ressalva
   cita (b) e (c); incluo (a) porque a thread de E/S que pede uma carga também a executa nela mesma [D]. Consequência: o `chunkExists` pode rodar em duas threads ao mesmo tempo (objeto
   único do Hodgepodge, R10); o passo 7 trata disso (§4).
4. **Frase para o `docs/02-arquitetura.md:265`.** Hoje diz que a região usa a porta "sem esperar a thread global" [V].
   Com a decisão 58a, a carga pedida por região continua proibida. Frase proposta (aplicada só no passo 11): *"É preciso
   uma porta única de carga de chunk por mundo. No Degrau C a carga roda na thread principal, salvo três exceções (a
   thread de E/S de chunks, a thread que segura o monitor do gerenciador de plugins e a parada). Thread de região não pede
   carga durante a fase; o Degrau B só delega como emergência. Executar a carga na região fica para depois do 1.0
   (pendência 32)."* A frase não diz que a região pede carga. Se a A10 for aceita, a frase ganha a quarta exceção (thread
   de fora que segura trava).

## 4. Estado compartilhado

**N** novo (da porta); **S** seguro como está; **R** corrida que já existe hoje, só registrada (não piora); **C** corrigido
no Degrau C.

| Item | Tratamento | Onde |
|---|---|---|
| Registro por chunk (estado, dono da carga, marca "com finally", marca de erro aninhado, pilha de amostra) | N: mapa concorrente por mundo, entrada só enquanto o chunk está em trânsito; "pronto" = está no mapa. Mais uma pilha por thread das coordenadas em carga, mexida **só** nos `try/finally` dos invólucros (detecção exata do aninhado, sem trava) [D]. A entrada nasce "pedido" no invólucro da carga síncrona e vira "carregando" no começo do corpo (§3.4); na carga assíncrona só nasce em `callStage2`, então o cancelamento com a etapa 1 rodando (AE:181-183, :206-215 [V-pré]) não deixa entrada esquecida (R4). Classes exatas: com quem escreve (passo 4) | núcleo da porta |
| Entrada órfã (exceção no meio da carga, apanhada por um plugin) | N: **limpa pela própria thread**, no `finally` do invólucro (CPS.loadChunk, CW.loadChunk, dreno, `callStage2`), que têm forma livre (bytes finais [V]). A entrada "sem finally" (mod chamando `originalLoadChunk` direto) nunca dispara ação do `corrigir`: só conta, e um pedido novo da mesma thread a troca (§3.4). O dreno do fim do tick só conta as "sem finally" que sobraram. **Nenhum `try/finally` novo em `originalLoadChunk`** (R14) | núcleo da porta; teste no passo 4 |
| Fila de pedidos ao dreno | N: estado atômico por pedido (`na fila` → `em execução` ou `desistiu`), §3.3 | núcleo da porta |
| Modo efetivo por mundo | N: muda em execução (comando, rebaixamento): campo `volatile` | núcleo da porta |
| Bandeira "parada em curso" | N: escrita uma vez, lida por todos (`volatile`) | linha nova perto de MS:566-587 |
| Mapa de chunks (`VCHM` → `ChunkBlockHashMap` + `ConcurrentHashMap`) | S: a porta publica e tira **só** pelos caminhos originais, para não pular a versão do mapa (Degrau B) nem o cache `chunkmap` (H01) [V-pré]. `VCHM.add` (VCHM:52-58) põe nos dois mapas sem conferir se havia outro objeto [V] | VCHM:52, :72 |
| `CPS.loadingChunks` (`HashSet` sem trava, CPS:84) | S/R: hoje só imprime aviso e segue (CPS:225-229 [V]); a porta não depende dele | — |
| `AsynchronousExecutor.tasks` (`HashMap`, AE:220) e `loadedChunks` | R: as exceções (a) e (b) já mexem nisso fora da principal hoje [D]. Com o modo `principal`, as outras threads deixam de mexer | — |
| `chunksToUnload` mexido por `CW.loadChunk` de thread de plugin (CW:285 [V]) | R hoje; com `principal`, o pedido vai para a principal | CW:278-296 |
| Objeto de coordenada único do `chunkExists` (Hodgepodge `FixAllocations`) | R: duas threads podem ler a resposta errada; com `FIX_CHUNK_LOAD_DURING_SAVE` ativo tende a "existe" errado, não "não existe" [V-pré]. C no passo 7: a decisão de **gerar** tomada fora da principal é contada, e a quarentena da §7 guarda o chunk do disco antes de qualquer gravação por cima | R10 |
| Listas de gravação do ACL (pendentes, coordenadas) | S: sob `syncLockObject` (ACL:228-249, :258-266) [V] | ACL |
| Cópia "em voo" do Hodgepodge (`LoadDuringSave`) | S: a porta passa por ela (R9) | bytes finais [V-pré] |
| Mapa "gravação falhou" e versão por coordenada | N: sob o mesmo `syncLockObject`; a conferência "velha não grava por cima de nova" fica dentro do monitor do `RegionFile` (§6.2) | ACL, RF |
| `RegionFile.write` | S: `synchronized` por arquivo (RF:186) [V] | RF |
| Agendador do Hodgepodge (`ChunkGenScheduler`), só da principal | S: a porta fica por baixo; ele continua chamando `provideChunk`, `populate`, `loadChunk` (R16) [V-pré] | — |
| Contadores da porta | N: atômicos; lidos pelo comando | — |

## 5. Os 4 caminhos de chunk: onde a porta entra (item 2)

Regra geral (R14, Q2 opção A): o patch **envolve por fora** e chama uma classe nossa. Nos métodos que os mods casam,
só chamadas `void` (`invokestatic`) novas: nenhuma variável local nova, nenhum `astore_3` novo, nenhum `return` novo,
nenhum `try/finally` novo. Retorno antecipado só onde já existe um e nenhum mod casa a forma (`CPS.loadChunk`, que já
tem o da guarda do B em CPS:176 [V]). **Métodos de forma livre** (nos bytes finais do boot `srv52` só há código do fork,
conferido por `javap` nesta correção [V]): `CPS.loadChunk(II,Runnable)`, `CIP.callStage2`, `CW.loadChunk(IIZ)`,
`RF.write`, `RF.getChunkDataInputStream`, `AnvilSaveHandler.flush`, `CS.unloadWorld` e `ACL.loadChunk` (`func_75815_a`)
(jar final, passo 1 [V]). Só neles a porta pode pôr `try/finally`, variável e `return` novos.

| Caminho | Onde a porta entra | Forma que não pode mudar (quem casa) | O que já existe ali |
|---|---|---|---|
| **1. `CPS.originalLoadChunk`** (CPS:216-303) | (i) começo, depois de ler o mapa: "entrada" (registra, detecta aninhado; no `corrigir` pode **lançar** erro, opção (b) da §3.4); (ii) logo antes de CPS:262: "vai publicar" (conta publicação por cima; aqui não dá para corrigir); (iii) depois da população (CPS:299): "pronto". Também a entrada de `CPS.loadChunk` (CPS:174-215), depois da linha do B em CPS:176, com o retorno antecipado do aninhado e do pedido ao dreno | bytes finais [V-pré]: `ChunkGenerationEvent.fire` da DragonAPI (offset 165, logo depois do `astore_3` do terreno), observador (307), `@WrapOperation` do Hodgepodge em `Chunk.populateChunk` (495), fim `aload_3; areturn` (514); o reparo Akashic exige **exatamente um** `fire` depois do `ASTORE` | guarda do B em `loadChunk` (CPS:176) e em `provideChunk` (CPS:311); observador em CPS:264 [V] |
| **2. `CIP.callStage2`** (CIP:36-77) | (i) começo, **depois** do teste de `null`: X passa a "carregando" (ou a entrada nasce, com `try/finally`, se veio do tick) e guarda o objeto em construção (opção (a) da §3.4); (ii) ramo `null` (CIP:37-40): não marca nada; passa pela porta antes de `originalLoadChunk` (hoje por fora da guarda do B, R3); (iii) antes de CIP:46: "vai publicar" (confere a marca de erro aninhado; no `corrigir`, coordenada ocupada → não publica, não chama `onChunkLoad`, marca "descartado" e sai; quem pediu recebe o objeto do mapa pelo ponto de troca depois de CPS:199, §3.5). Como `loadEntities` e o `ChunkDataEvent.Load` rodam antes, em CIP:43-44 [V], o `corrigir` também confere a ocupação já no item (i), para o evento não rodar para um objeto que vai ser descartado (R12); (iv) depois de CIP:76: "pronto" | nenhum código de mod na classe nos bytes finais [V-pré]: forma livre. O arquivo vem de patch | nenhum gancho do Hoshiestar [V-pré] |
| **3. `CW.loadChunk(x,z,false)`, `chunkLoadPostProcess`, `regenerateChunk`** (CW:232-302) | `loadChunk(x,z,false)`: entrada da porta (com o dreno, porque plugin chama de thread assíncrona). `chunkLoadPostProcess` (CW:299): "vai publicar" + "pronto" (no `corrigir`, ocupada → não publica de novo). `regenerateChunk` é **troca intencional**: caminho "trocar" explícito (descarga certa do velho com `onChunkUnload`, depois publicar o novo), atrás do interruptor; hoje a descarga do começo só entra na fila (CW:233 → `unloadChunk`, CW:214-229) e o novo é posto por cima do velho [V] | nos bytes finais, o único código de mod em `CraftWorld` é o `@Constant` da AkashicBellow em `getBlockAt` [V-pré]: forma livre nos métodos de carga | nenhum gancho do Hoshiestar [V-pré] |
| **4. Saída `CPS.unloadQueuedChunks`** (CPS:511-590) | só registra (Q4a): "descarregando" antes de `onChunkUnload` (CPS:553), "fora" entre CPS:571 e CPS:573, **antes** do `return` de CPS:576 (senão o último chunk de uma dimensão que descarrega fica "descarregando" para sempre) [V]; nos ramos sem descarga (evento cancelado, mantido por atividade) registra o motivo. Fluxo igual | nos bytes finais há um patch da DragonAPI (`STOPWORLDUNLOAD`: depois do primeiro `DimensionManager.shouldLoadSpawn`, só descarrega a dimensão se `playerEntities.isEmpty()`) e nenhum mixin; o `SPEEDUP_CHUNK_UNLOAD` do Hodgepodge não está aplicado [V, passo 1]. A porta não põe chamada a `shouldLoadSpawn` antes da original | nenhum gancho do B na saída [V-pré] |
| **Fachada `VCHM.add`** (VCHM:52) | segundo controle: se já há **outro** objeto na coordenada, conta com pilha. Pega também quem chama a fachada ou usa reflexão (R1). Em `VCHM.remove` (VCHM:72), registra a saída fora do caminho 4 | `VCHM` e `ChunkBlockHashMap` sem código de mod nos bytes finais [V-pré]; nenhum mod chama `add`/`remove` na fachada pelo nome SRG (`docs/12` §2.1) | `add` não confere ocupação (VCHM:52-58) [V] |

Notas:
- `add` é `void` e não sabe do resto: quem chama ainda faz `loadedChunks.add`, `onChunkLoad`, evento e vizinhos. Por isso
  "uma vez só" (R12) fica no nível de cada caminho, não só em `VCHM.add`.
- **Ordem com o Degrau B:** a porta entra **depois** das guardas de CPS:176 e CPS:311. Uma thread de região com a fase
  rodando nunca chega à porta pelo caminho normal (o B delega). Se chegar por fora (ramo `null` da CIP, ou mod chamando
  `originalLoadChunk` direto), a porta conta como violação dela, sem chamar nem mudar o código do B. Se também chama o
  contador do B: decisão do passo 5, com o `revisor-concorrencia`.
- **Nada dentro de `readChunkFromNBT`/`writeChunkToNBT`** (R13: o ChunkAPI cancela no começo, sem condição).
- **Nomes e efeito de `loadChunk(II)` e `provideChunk(II)` iguais** (R15: chamados por reflexão pelo DimDoors-Chunk-Gate).
- **Sem método novo `(int,int)->Chunk` em `ChunkProviderServer`:** o ChunkGate (Akashic-DimDoors-Chunk-Gate-Fix) acha o
  método de carga por reflexão pelos nomes `loadChunk`, `func_73158_c`, `func_73154_d` e `func_73239_e` e, por último
  recurso, pelo primeiro método declarado `(int,int)->Chunk` do CPS; a porta não acrescenta nenhum [V, passo 1].

## 6. Gravação que falha (item 3; decisão 58b)

### 6.1 Onde a falha acontece de verdade

- `ACL.writeNextIO` tira o chunk da lista **antes** de gravar (ACL:265-266) e o `catch` só imprime (ACL:275-278) [V].
- **`RegionFile.write` engole a `IOException`** (RF:186, `catch` em RF:267-268, só `printStackTrace`) [V]. Disco cheio e
  erro de E/S **não chegam** ao `catch` de `writeNextIO`. Para o ACL e para o Hodgepodge, a gravação "deu certo"; o
  Hodgepodge apaga a cópia em voo e o dado novo some [D a partir de V]. Isto corrige o `docs/12` §2.6, que punha a falha
  no `catch` de `writeNextIO`.
- **Gravação por cima:** com o mesmo número de setores, grava no mesmo lugar (RF:208-210) [V]. Uma falha no meio pode
  estragar também a versão do disco [D; efeito NV]. Fica fora do C (§19), com pergunta A7.
- **Chunk grande demais:** com o salvamento estendido desligado, `write` faz `return` calado, sem exceção (RF:199-205)
  [V]; o padrão no fork é `true` (`CrucibleConfigs.java:137`, lido em RF:19); o valor efetivo na cópia não é premissa do
  plano (passo 1). É gravação que falha sem aviso: o sinal de falha (§6.2 item 1) cobre também esse `return`.
- O que **sobe** até o `catch` de `writeNextIO` (ACL:275-278): erro que não é `IOException` (por exemplo, erro ao
  serializar o NBT no `FastChunkWrite` do Hodgepodge, ou fluxo nulo) [D a partir de V-pré]. Esse `catch` também liga o
  sinal de falha (§6.2 item 1).
- **Perda antes da fila:** em `saveChunk`, erro em `writeChunkToNBT` ou num ouvinte de `ChunkDataEvent.Save` cai no
  `catch` de ACL:223-226 e o chunk nem entra na lista [V]. Na descarga, `onChunkUnload` roda **antes** de salvar (CPS:553-554
  [V]); o chunk sai do mapa mesmo assim. Pergunta A8.

### 6.2 Desenho recomendado: M1, "guardar só para leitura" (ideia do Moonrise, reescrita)

Requisitos (cada um vira teste do passo 8). **Invariante (corrigido na revisão):** a entrada de X em "falhou" é sempre
a versão **mais nova já enfileirada** de X, e nenhuma versão velha é gravada por cima de uma nova já gravada.
1. **Sinal de falha.** O `catch` de RF:267, o `return` calado de chunk grande demais (RF:204) **e o `catch` de
   `writeNextIO` (ACL:275-278)** passam a avisar a nossa classe. O sinal é por thread, **zerado antes** de cada gravação
   e lido por `writeNextIO` **depois** do `try/catch` de ACL:271-278 (não "logo depois de `writeChunkNBTTags`", ponto que
   a exceção pula), na mesma thread (o `RF.write` roda no `close` do fluxo, dentro de `writeChunkNBTTags`, ACL:286-288
   [V]). Nenhuma mudança na forma de `getChunkDataOutputStream` (R14). Em `writeNextIO`, nenhuma chamada nova a
   `List.remove(int)` (o `@Redirect markInFlight` do Hodgepodge casa essa chamada); em `addChunkToPending`, nenhuma
   chamada nova a `queueIO` (redirect `queueDrain`); em `chunkExists`, a porta não guarda o `ChunkCoordIntPair`, que é
   um objeto reaproveitado do Hodgepodge (`chunkExistsReusable`) [V, passo 1].
2. **Versão por coordenada.** `addChunkToPending` (ACL:229-251) dá a cada gravação um número crescente, sob
   `syncLockObject`, e guarda "versão mais nova enfileirada" de X. Quem grava sabe a versão do que tirou da lista (a
   versão anda pela identidade do objeto NBT: ele nasce novo em cada `saveChunk` (ACL:216) e o mesmo objeto passa por
   `PendingChunk` (ACL:241/247), `writeNextIO` (ACL:265) e `writeChunkNBTTags` (ACL:287); o Hodgepodge já usa essa
   identidade em `clearInFlight` [V, passo 1]. Mapa por identidade NBT → versão sob `syncLockObject`, e um valor por
   thread posto em `writeNextIO` antes de `writeChunkNBTTags` e lido em `RF.write`, mesma thread [D]; o mapa de versões
   só guarda coordenadas em trânsito). **"Em trânsito" inclui** estar pendente, em voo em qualquer gravador, em "falhou"
   e na cópia da tentativa final: a versão gravada de X só sai do mapa quando nenhuma dessas vale (achado da
   reconferência: com a regra estreita, a tentativa final gravava v1 por cima de v2; modelo `HVersaoLimpa`, §23).
3. **Na falha,** sob `syncLockObject`, o NBT entra em "falhou" **só se** a versão dele ainda é a mais nova enfileirada
   de X. Se uma versão mais nova já entrou (pendente, em voo ou já gravada), a velha é descartada com contador: a nova
   ganha. Isso fecha a ordem que a revisão achou: v1 sai da lista e começa a gravar; v2 entra; v1 falha **depois**; sem a
   conferência, v1 ficaria em "falhou" com v2 no disco, e a carga seguinte (ou a tentativa final) traria v1 de volta. Basta
   a trava `syncLockObject`: versão nova gravada sempre foi enfileirada antes. Tudo **antes** de o `@Inject RETURN` do
   Hodgepodge apagar a cópia em voo. Nada volta à fila. `writeNextIO` não ganha `return` novo (o `RETURN` do Hodgepodge
   pega todo `return`) e devolve o mesmo valor de hoje.
4. **Velha nunca por cima de nova no disco.** Dentro do `RF.write` (forma livre, `synchronized` por arquivo, RF:186 [V];
   as duas gravações da mesma coordenada caem no mesmo arquivo), antes de gravar: se a versão já gravada de X é mais nova
   que a desta gravação, não grava (conta). No sucesso, guarda a versão gravada. Isso cobre a tentativa final e qualquer
   segundo gravador (antigo item 8). No fork de hoje a principal não drena a fila de gravação: o `CommandSaveAll` não é
   registrado (`ServerCommandManager.java:88-94`, comentado) e o `save-all` do Bukkit só chama `saveAllChunks(true)`,
   que não drena [V, passo 1]. Plugin que chame `saveChunkData` [NV]. Nenhuma trava nova é segurada fora do monitor do
   arquivo; `syncLockObject` nunca é pego dentro do `RF.write`.
5. **Leitura:** `loadChunk__Async` e `chunkExists` consultam "falhou" **depois** de pendentes e em voo e antes do disco,
   no corpo original (que só roda quando o começo injetado pelo Hodgepodge não achou nada), e pendentes e "falhou" são
   lidos **no mesmo bloco** `synchronized`. `chunkExists` responde "existe" para entrada em "falhou" (senão a porta
   geraria por cima, R10).
6. **Regra 1 (a gravação mais nova sempre ganha):** além do item 3, a entrada "falhou" de X sai, sob `syncLockObject`,
   quando uma versão mais nova de X entra em `addChunkToPending`.
7. **Nova tentativa sem fila:** o chunk lido de "falhou" é gravado de novo pelo caminho normal na próxima gravação dele
   (com versão nova). A descarga sempre salva (CPS:554 chama `safeSaveChunk` sem conferir se mudou [V]). Chunk que não
   volta a carregar fica em "falhou" até o fim da vida daquele mundo (item 8).
8. **Regra 2 (falha permanente não prende `saveExtraData` nem a parada) e fim da vida do mundo:** nada é reenfileirado,
   então o laço `while (writeNextIO())` (ACL:297) e o `waitForFinish` acabam como hoje [D]. O mapa "falhou" mora na
   instância do ACL do mundo. A **tentativa final** (uma por entrada, pelo caminho do item 4, sem segurar
   `syncLockObject` durante a escrita) roda na mesma thread que faz o `flush`, em dois lugares:
   - **na parada**, depois do laço de `flush` de todos os mundos (MS:625-630 [V]); o `flush` fecha os arquivos de região
     de **todos** os mundos (`AnvilSaveHandler.java:62` → `RegionFileCache.clearRegionFileReferences` [V]; `RF.close`,
     RF:303, não é `synchronized` [V]), por isso a tentativa roda depois do último `flush`, na mesma thread, e fecha os
     arquivos de novo no fim;
   - **na descarga de uma dimensão**, que acontece em jogo normal (CPS:574-575 → `DimensionManager.unloadWorld` →
     `CraftServer.unloadWorld`, CS:971-1008 [V]): logo depois do `handle.flush()` (CS:996), num `finally` que roda também quando `saveAllChunks` lança `MinecraftException` (o `flush` fica dentro do `try`, CS:993-1002 [V]); antes, espera a File IO Thread terminar as gravações daquele ACL, para nenhuma falha cair num mapa que ninguém mais lê; se a tentativa fecha de novo os arquivos de região de todos os mundos com as threads de E/S lendo: decidido e testado no passo 8. Com `save = false` (CS:993) não
     há `flush`: as entradas vão direto para o arquivo à parte, sem tentativa.
   O que falhar de novo vai para um **arquivo à parte** por mundo (formato: pergunta A9), com aviso alto no log e no boot
   seguinte. Com disco cheio esse arquivo também pode falhar: aí só o log, e o admin fica sabendo quais chunks. Sem isso,
   uma dimensão vazia que descarrega sozinha perderia as entradas calada, e a dimensão voltaria lendo o disco velho.
   `gravacao.prazo_final_s` é **um orçamento total** da parada (todos os mundos juntos), não por mundo; na descarga de
   dimensão vale o mesmo valor só para ela. A ordem exata dos ganchos: passo 8.
9. **Limite de memória:** número máximo de entradas em "falhou" por mundo; passou do limite, aviso alto a cada minuto
   (não descarta nada).

Modelo da regra (`HFalhou2`, §23): os três cenários do revisor (B, C) e mais dois (corrida sem falha; v1 e v2 falhando)
dão a versão nova na carga e no disco; tirar a conferência do item 3 ou do item 4 faz o modelo falhar.

Opções descartadas (pré-desenho §C.3): **M2** reenfileirar com versão e limite (briga com o laço do `SaveQueue` do
Hodgepodge e precisa de versão no `PendingChunk`; o M1 corrigido usa versão, mas sem reenfileirar nem mudar o
`PendingChunk`); **M3** arquivo reserva na hora (com disco cheio também falha). O M3 fica como último recurso, dentro do
item 8.

## 7. Erro de geração e de leitura (decisão 58d)

O estudo não dá uma recomendação concreta: o item 17 da tabela do Moonrise diz só "decisão do admin; o projeto prefere
segurança do mundo (regra 3)" (`/srv/hoshie/investiga/estudo2-moonrise.md:193` [V]). A decisão 58d pede para seguir o
estudo **priorizando não perder bloco**. Fatos lidos:

| Caso | O que acontece hoje | Fonte |
|---|---|---|
| E1. Exceção no terreno (`currentChunkProvider.provideChunk`) | relatório de crash e `ReportedException`: o servidor para e a parada salva. O chunk nunca entrou no mapa | CPS:244-256 [V] |
| E2. Exceção na população | `func_150809_p` já marcou o chunk como populado (CPS:427; `Chunk.java:1525-1527`) [V]; não há `catch` em `populate` (CPS:421-467) [V]; `BlockSand.fallInstantly` fica `true` se a exceção sair dos populadores Bukkit (sem `finally`, CPS:434-459) [V]. A exceção sobe até quem pediu; se a DragonAPI ou a CoFH apanham antes: [NV]. Ouvinte Bukkit de `ChunkPopulateEvent` (CPS:460) que lança é engolido em `SimplePluginManager:522`; a exceção da população só sobe até quem pediu para geradores, DragonAPI e CoFH [V, passo 1] | CPS:421-467 |
| E3. Chunk que existe no disco e falha na leitura | `IOException` vira `null` (CIP:21-25) [V]; chunk sem `Level` ou sem `Sections` também vira `null` (ACL:154-162) [V]; `RF.getChunkDataInputStream` devolve `null` calado com o cabeçalho dizendo que o chunk existe (setor fora do arquivo, tamanho inválido, compressão desconhecida, `IOException`: RF:113-163) e isso parece "não existe" [V, passo 1]; o ramo `null` chama `originalLoadChunk`, que **gera um chunk novo**; na gravação seguinte ele vai por cima do velho no disco | CIP:37-40; CPS:233-262 [V] |
| E3b. Qualquer exceção na carga síncrona | `safeLoadChunk` apanha **qualquer** `Exception` (CPS:375-378) [V]: erro na leitura, em `loadEntities`, num ouvinte de `ChunkDataEvent.Load` (os dois rodam dentro de `ACL.loadChunk`, ACL:85-97 [V]) ou em `recreateStructures` (CPS:367) vira `null`, e `originalLoadChunk` segue para a geração. Mesmo efeito do E3, com mais gatilhos | CPS:347-379; ACL:85-97 [V] |

Opções e recomendação (pergunta A4 na §21; tudo atrás de interruptor):
- **E1:** manter como hoje (parar). É o que o estudo chama de segurança do mundo e não perde bloco. A porta só acrescenta
  ao relatório o contexto (mundo, chunk, gerador, quem pediu) e limpa o registro.
- **E2:** manter a exceção subindo como hoje (não engolir: engolir deixaria o chunk meio decorado e marcado como pronto,
  em silêncio). A porta registra qual gerador falhou (passo 10). O `fallInstantly` preso fica anotado para a geração em
  paralelo (é estado global, §19).
- **E3 e E3b, recomendado entrar no C:** antes da **primeira gravação** sobre uma coordenada que estava salva no disco mas
  cuja leitura falhou (por qualquer um dos gatilhos acima), a porta copia os bytes velhos daquele chunk para uma **quarentena** por mundo e avisa no log. O jogo
  segue como hoje (chunk novo), mas o chunk velho não se perde e o admin pode restaurar. Alternativa mais dura:
  `leitura.ao_falhar: parar` (não gera; o servidor para com relatório). Recomendação: `quarentena` como padrão. A
  quarentena tem interruptor próprio (`leitura.ligado`, §11), que vale mesmo com a porta desligada. A marca "leitura
  falhou" nasce numa thread (E/S de chunks ou principal) e é usada em outra (File IO Thread ou `saveExtraData`), perto
  do mapa "falhou" da §6: por isso o passo 9 tem parte de concorrência (§13).
  Como saber "estava no disco" (passo 1): pelo cabeçalho do próprio `RegionFile` (`chunkExists`/`isChunkSaved`,
  RF:109-110 e 287-288, deslocamento ≠ 0, em memória), consultado só no ramo que falhou: de preferência dentro de
  `getChunkDataInputStream` (forma livre), nos `return null` com deslocamento ≠ 0, sob o monitor do arquivo; mais o
  `catch` de CIP:23, os `return null` de ACL:154-162 e o `catch` de CPS:375. Marca só se a cópia não veio da lista
  pendente nem da em voo. Nenhum byte de chunk é lido por fora [V no código; D o desenho].

## 8. Configuração por mundo (item 5)

**Fatos [V-pré, conferidos na coleta]:** as chaves do `hoshiestar.yml` são campos de `HoshiestarConfig` (tipos boolean,
int, long, double, String; `HoshiestarConfig.java:60`). Listas por dimensão hoje são texto com números separados por
vírgula (`orcamento.nunca_cortar_dimensoes`, `:369-371`; `orcamento.sempre_junto_dimensoes`, `:384-386`). O paralelo
aceita uma dimensão só (`paralelo.dimensao`, `:435-437`). A região é feita de **seções fixas de 16×16 chunks**
(`MapaSecoes.java:18-19`); seções a até `RAIO_JUNCAO = 3` se juntam (`Regionizador.java:23`); já existe o construtor
`Regionizador(int raio)`, mas o único uso é `new Regionizador()` (`orcamento/Nucleo.java:58`).

**O que muda por mundo, e o risco para o Degrau B:**

| Por mundo | Toca o núcleo do B (11 classes)? | Toca código revisado do B? | Recomendação |
|---|---|---|---|
| Porta ligada/desligada e modo | não | não | **entra** |
| Conserto da gravação ligado/desligado | não | não | entra, mas recomendo deixar ligado em todos (segurança de disco) |
| Quarentena de leitura (§7) | não | não | entra |
| **Raio de junção** (quantas seções vizinhas viram uma região) | não | nenhum arquivo de `paralelo/` (grep de `RAIO` em `paralelo/` vazio [V]); muda o **interior** do `Regionizador` (hoje uma instância por servidor com um campo `raio` só, `Regionizador.java:18-19,27-36` [V]: passa a guardar o raio por índice de dimensão), quem o cria (`orcamento/Nucleo.java:58`) e **a suspensão por seção desconhecida** (`orcamento/Nucleo.java:653`, que usa a constante `Regionizador.RAIO_JUNCAO` [V] e alimenta a guarda G2 do Degrau B, `paralelo/Classificador.java:28,101` [V]); muda o mapa que o B lê | **entra**, com mínimo 1 (raio 0 quebra a premissa "a borda de uma região nunca encosta em chunk ativo de outra", `docs/02` §5) e revisão de concorrência. `Nucleo.java:653` passa a usar o raio do mundo da seção. O efeito de "suspensa" com raio diferente de 3 na G2 não foi verificado [NV]: o passo 3 testa. Raio 1 ou 2 com o paralelo ligado nunca foi testado: o teste 5 da §14 roda com raio 1 e 4. O observador (`observador/Foto.java:26`, `Regioes.java:38` [V]) tem a própria constante 3, só para medição: fica com 3, dito no relatório |
| "Mundo inteiro = uma região" | não | não (já existe: `orcamento.sempre_junto_dimensoes`) | já existe; só passa a aceitar nome de mundo |
| **Tamanho da seção** (16×16 chunks) | não | **sim**: 5 linhas em `paralelo/` (`FaseParalela:750`, `GanchosParalelo:450,461,837`, `OrdenadaJogo:134`) mais 7 em `Mapa`, `Regionizador` e `orcamento/Nucleo` [V-pré]; muda a chave de 8+28+28 bits de `MapaSecoes` | **fica fora** salvo decisão do admin: mexe em código revisado do B e obriga a repetir os testes dele |

**Desvio do pedido, dito com clareza:** o admin pediu "tamanho de região por mundo". Este plano entrega o tamanho de
região pelo **raio de junção** (região maior ou menor, mínimo 1) e pelo "mundo inteiro = uma região". O **tamanho da
seção** fica fixo, pelo motivo da tabela. Se o admin quiser seção por mundo mesmo assim, vira um passo extra (3b) com
revisão de concorrência e repetição dos testes 1 a 5 do Degrau B. Pergunta A3 na §21.

**Como nomear o mundo e formato da chave (recomendação):** aceitar **nome do mundo ou número da dimensão** na mesma
lista (o admin pensa em "survival", "SkyBlock", "SMP"; o número de cada um na produção é [NV]). O nome é resolvido para a
dimensão quando o mundo carrega; nome que não existe = aviso no boot, sem recusar o resto. Formato: texto, como as
listas que já existem, para não mudar o leitor de config (ex.: `"survival:3,smp:2,skyblock:mundo"`). Pergunta A3.

**O paralelo continua com uma dimensão** (`paralelo.dimensao`); várias dimensões no paralelo não entram no C.

## 9. Convivência com o Degrau B e os demais recursos

| Recurso | Regra |
|---|---|
| Núcleo de concorrência do B (11 classes `NUCLEO`) | **intocado** (51d). CRC igual ao jar de controle é critério de pronto de todo passo |
| Guardas do B (CPS:176, CPS:311), `Delegados`, portão | intocadas; a porta vem depois delas. A carga delegada pelo B (emergência) roda na principal e passa pela porta como carga da principal |
| Invariantes do B (versão do mapa, listas) | a porta publica e tira só pelos caminhos originais. O dreno roda com a fase fechada |
| Observador (CPS:264) | mantido; passa a receber da porta quem pediu cada carga (§17, issue #10) |
| Chunkmap / H01 | inalterado; a porta não escreve no cache |
| Orçamento | o mapa de regiões continua dele; o raio por mundo entra no `Regionizador` (§8). O tempo do dreno conta como global, não de região |
| Parada (`MaquinaDeParada`) | a bandeira (c) nasce nos mesmos pontos da regra de parada do B (MS:566-587 e `RestartCommand.java:27`); quem acorda volta pela guarda do B (§3.3); a única espera sem prazo de desistência é a da thread de fora com o pedido já em execução na principal, que termina quando a carga termina (§3.3, resíduo no risco 15) |
| Vigia | o dreno marca "porta: N pedidos"; esperas longas despejam pilhas |
| Hodgepodge (`ChunkGenScheduler`, `LoadDuringSave`, `SaveQueue`, `FastChunkWrite`) | conviver (Q5); nenhuma chamada nem cópia do código dele (decisão 23); a porta fica por baixo (R16) |
| SaveRelief | fica com o admin (58e); a porta não toca `saveAllChunks`. A SaveRelief tem `@Inject` HEAD em `MinecraftServer.stopServer`, `WorldServer.saveAllChunks` e `DimensionManager.setWorld`; a bandeira (c) do passo 6 em `stopServer` é patch na fonte e convive com o HEAD do Mixin; o passo 6 confere a ordem no boot [V, passo 1] |

## 10. Falhas e modo seguro

- **Erro no nosso código** (registro, dreno, controle de publicação): registra, conta, e aquele pedido segue pelo caminho
  original (como `contar`). Três erros do nosso código no mesmo mundo em 1 minuto: o mundo volta para `contar` até o
  próximo boot, com motivo no estado.
- **Espera longa** (dreno, fatia vencida): despeja pilhas. Prazo vencido antes do começo: §3.3 (volta pela guarda do B,
  recuo). Fatia vencida com a principal presa numa trava da thread que espera: log alto de trava provável.
- **Publicação por cima vista em `contar` ou em `originalLoadChunk`:** só conta, com pilha (corrigir ali não dá).
- **Deadlock:** nenhuma thread espera a carga de outra (§3.5). Quem espera a principal tem prazo enquanto o pedido não
  começou; depois espera o fim (§3.3). Quem segura monitor não entrega (proposta A10); as exceções não esperam (§3.2). O
  pedido aninhado nunca espera (§3.4). Nenhuma trava nossa é segurada ao chamar código de jogo [requisito para o passo 4].
  Resíduo: trava que a regra A10 não vê, como `ReentrantLock` (risco 15).
- **Parada:** bandeira (c); pedidos ainda na fila acordam e voltam pela guarda do B; a tentativa final da gravação (§6.2
  item 8) tem orçamento total.
- **Chave geral:** `porta.ligado: false`, `gravacao.ligado: false` e `leitura.ligado: false` = nenhum gancho roda
  (campo `static final`, mesmo teste de bytecode dos outros recursos).

## 11. Chaves do `hoshiestar.yml` e comando

Nomes e padrões são proposta (o passo 3 fecha). Listas por mundo usam texto, como as listas que já existem.

```yaml
porta:
  ligado: false              # chave do recurso. false = nenhum gancho roda (comportamento original)
  modo: contar               # contar | principal | corrigir (padrão para todos os mundos ligados)
  mundos: ""                 # vazio = todos; ou lista de nomes ou números de dimensão: "survival,smp,7"
  modo_por_mundo: ""         # exceções ao modo: "skyblock:contar,smp:principal"
  aviso_espera_ms: 1000      # fatia da espera de thread de fora no dreno (só avisa e despeja pilhas)
  prazo_ms: 5000             # pedido ainda na fila depois disso: a thread de fora volta ao caminho de hoje pela guarda do B, e conta (§3.3; valor no passo 6)
  recuo_s: 60                # depois de um prazo vencido, os pedidos daquela thread não esperam por esse tempo (§3.3)
  trava_nao_entrega: false   # thread de fora que segura monitor carrega ela mesma (proposta A10); fica false até o "sim" do admin
  aninhado_geracao: erro     # no corrigir, pedido aninhado durante a geração: erro | contar (pergunta A1)
  aninhado_etapa2: devolver  # no corrigir, pedido aninhado na etapa 2: devolver | erro (pergunta A1)
leitura:
  ligado: false              # política de leitura que falha (§7), independente da porta. false = comportamento original
  mundos: ""                 # vazio = todos
  ao_falhar: quarentena      # chunk do disco que falhou na leitura: quarentena | parar | original (§7)
gravacao:
  ligado: false              # conserto da gravação que falha (§6). false = comportamento original
  mundos: ""                 # vazio = todos
  max_falhou: 4096           # entradas em "falhou" por mundo antes do aviso alto (nada é descartado)
  prazo_final_s: 30          # orçamento TOTAL da tentativa final na parada (todos os mundos); na descarga de dimensão, o mesmo valor só para ela
regioes:
  raio_por_mundo: ""         # raio de junção por mundo, mínimo 1: "skyblock:1,smp:4"; vazio = RAIO_JUNCAO (3)
```

**Recusas no boot** (motivo no log e no estado; o recurso afetado fica em `contar` ou desligado): modo `principal` ou
`corrigir` sem veredito do passo 1 para alguma injeção nos métodos tocados; jar de terceiros com SHA-256 diferente do
revisado (o mundo fica em `contar`); `regioes.raio_por_mundo` com valor menor que 1; nome de mundo que não existe (só
aviso). **Comando `hoshie porta`:** `estado` (modo efetivo por mundo e motivo, contadores, pedidos no dreno, maior
espera, entradas em "falhou" e em quarentena); `pilhas [n]` (as amostras de pilha de aninhado, cruzado, publicação por
cima, carga fora da principal, sem nome de jogador); `quem <x> <z>` (quem pediu aquele chunk, a pergunta do chunk
(0,0)); `modo <m>` (só para mais seguro). Só com `-Dhoshiestar.porta.teste=true`: `injetar` (passo 2).

## 12. Passo 0: Java 21 nas classes `hoshiestar.*` (item 1; decisão 57)

### 12.1 O que já se sabe

- Tudo em bytecode 65: reprovado (reobf do ForgeGradle falha com `NestHost requires ASM7`; corrigido isso, o boot morre
  no "Needle not found" do NEI/CCC) (pendência 24; `/srv/hoshie/investiga/java21-etapa1.md`) [V-pré].
- Só `hoshiestar.*` em 65 no mesmo jar: o build quebra igual, porque o `ReobfExceptor` lê o jar inteiro com ASM antigo;
  remendar essa classe deu `BUILD SUCCESSFUL` numa cópia (`ws65`); o boot dessa opção não foi testado [V-pré].
- **O javac 8 recusa compilar contra classe 65** ("class file has wrong version 65.0, should be 52.0"; teste no
  pré-desenho, pasta `scratchpad/j8x`) [V-pré]. Então o código em 52 (patches nas classes do Minecraft e `hoshiestar.*`
  atual) **não pode citar** classe 65 na compilação. A dependência só pode ir de 65 para 52.
- **Excluir o prefixo `hoshiestar.` inteiro dos transformadores quebra as classes de hoje** [V-pré]: elas saem do jar com
  nomes ofuscados (no jar, `ColetaFatosJogo` lê `mt.s`; no dump do boot, `WorldServer.field_73012_v`), e a tradução de
  nomes do FML é um dos transformadores que a exclusão desliga (`FMLDeobfTweaker.java:27`; `LaunchClassLoader` do RFB
  1.1.0 com `addTransformerExclusion(String)`, conferido por `javap`).
- O ponto de boot para a exclusão existe: `CrucibleCoremodHook`, antes de `Class.forName("hoshiestar.Inicio")`, onde o
  Crucible já chama `addClassLoaderExclusion` (`src/.../CrucibleCoremodHook.java:11,24`) [V].
- Os caminhos (a) e (b) da decisão 57 **andam juntos**, não são alternativos [D, pré-desenho §E.4]: (b) tira as classes
  novas da frente dos transformadores; (a) é o que deixa uma classe 65 citar o Minecraft com os nomes certos. **O passo 0
  testa os dois** (§12.2 e item 6 da §12.3), porque a decisão 57 pede os dois.

### 12.2 Desenho a provar ("dá")

- **Pacote novo** (nome a decidir; ex.: `hoshiestar.j21.*`), num conjunto de fontes próprio, compilado com javac 21
  `--release 21`, **posto no jar depois do reobf** (fora do `obfuscateJar`), para o `ReobfExceptor` nunca o ler.
- **Núcleo sem nenhuma referência a classe do Minecraft:** o núcleo da porta é Java puro (como o núcleo do Degrau B) e
  fala com o jogo por interfaces. Ele **não precisa de reobf** e a exclusão dos transformadores não quebra nada.
- **Caminho (a), provado no mesmo protótipo:** uma segunda classe 65 do pacote novo que **cita o Minecraft** (por
  exemplo, um adaptador que lê um campo de `WorldServer` e chama um método de `ChunkProviderServer`), compilada contra os
  nomes MCP e remapeada à parte para os nomes de execução (classe MCP, membro SRG) com SpecialSource
  (`com.anatawa12.forge:SpecialSource:1.11.1` já está no `buildSrc`, com ASM 9.8 [V-pré]), fora do `obfuscateJar`. Se
  isso passar (item 6 da §12.3), os **adaptadores** do C (o código que fala com o jogo) também nascem em 65, atrás da
  fachada 52.
- **Fachada 52:** interfaces em `hoshiestar.*` (bytecode 52) que os ganchos chamam; a implementação 65 se registra no
  boot por reflexão (`Class.forName` + interface). Classe 65 que não carrega = a porta e a gravação **recusam ligar**
  (comportamento original), com motivo no log.
- **Exclusão** do prefixo do pacote novo (e só dele) em `CrucibleCoremodHook`, antes de carregar qualquer classe dele.
- As classes `hoshiestar.*` atuais seguem em 52, com CRC igual (51d).

### 12.3 Critério objetivo (pré-desenho §E.5)

**"Dá"** só se tudo abaixo passar:
1. `servidor/build.sh` com saída 0; classes do pacote novo em major 65; as classes soltas do jar (inclusive `hoshiestar.*`
   e o núcleo do B) com CRC igual ao jar de controle. As classes do Minecraft vão nos `binpatches.pack.lzma`, que não sai
   igual byte a byte: para elas, comparar o `build/tmp/recomp_obfed.jar` dos dois builds, ou as classes do dump do boot.
2. `servidor/test.sh` com saída 0 (JVM do 21), com um teste que carrega uma classe 65 com classe aninhada (nestmate),
   concatenação de texto por `invokedynamic` e `VarHandle`.
3. Boot na cópia `base-68` até o "Done", cliente real entra, `stop` limpo. Com `-Drfb.dumpLoadedClassesPerTransformer=true`,
   o pacote novo não passa por transformador de terceiros; o conjunto de pares (transformador, classe do servidor) e os
   avisos de transformador iguais ao controle 52.
4. A classe 65 roda em jogo (autoteste) sem `IllegalAccessError` nem `NoSuchFieldError`.
5. `ResolvedorDeGanchos` (`ClassVisitor(ASM5)` com `catch Throwable`, `ResolvedorDeGanchos.java:109` [V-pré]) não perde
   gancho em silêncio com classe 65 (passa a ler com ASM 9 ou recusa com aviso).
6. **Caminho (a):** a classe 65 que cita o Minecraft sai do remapeamento com os nomes de execução (conferido por `javap`
   no jar: nenhum nome MCP de membro sobrando), carrega no boot sem `NoSuchFieldError`/`NoSuchMethodError` e, no
   autoteste em jogo, lê o valor certo e chama o método certo.

**Três vereditos possíveis:**
- **"Dá"**: itens 1 a 6 passam. Núcleos e adaptadores novos em 65 (§12.4).
- **"Dá só (b)"**: itens 1 a 5 passam e o 6 falha. Núcleos novos em 65 (não citam o Minecraft); adaptadores em 52.
- **"Não dá"**: algum dos itens 1 a 5 falha e o conserto exigiria mudar jar de mod, `config/`, as classes 52 já
  revisadas, ou compilar as classes do Minecraft com outro javac.

### 12.4 O que muda nos passos seguintes

| | "Dá" | "Não dá" |
|---|---|---|
| Onde mora o código novo | núcleo da porta (passo 4), núcleo da gravação (passo 8) e o núcleo de medição (passo 10) no pacote 65; com "dá", também os adaptadores (passos 5 a 9); com "dá só (b)", adaptadores em 52. Ganchos chamados pelos patches, comando e config sempre em 52 | tudo em `hoshiestar.porta.*` e `hoshiestar.gravacao.*`, bytecode 52, javac 8, como hoje |
| API que pode usar | `VarHandle`, `Thread.onSpinWait`, `StackWalker` (despejo de pilha barato); threads virtuais **nunca** em código com `synchronized` (44a3) | só Java 8: `ConcurrentHashMap`, `ReentrantLock`, `LockSupport`, `Atomic*`. O desenho da porta cabe todo aqui |
| `servidor/test.sh` | etapa nova: javac 21 `--release 21` para o pacote novo e os testes dele; o resto igual | igual a hoje |
| Mutações (`mutacoes-*.py`) | bateria nova da porta chama o javac 21; a do núcleo do B fica no javac 8 | bateria nova no javac 8, como a do B |
| Pendência 30 (`CompiladorJ8` sem prazo; `jar_classes.py` usa o `unpack200` do JDK 8) | entra no passo 0: o compilador de teste ganha prazo e a variante 21 | segue como está (não bloqueia) |
| Núcleo do Degrau B | intocado (51d) | intocado (51d) |

### 12.5 Desvio declarado (o que o C não põe em Java 21)

**Vereditos:** o admin pediu "dá" ou "não dá". "Dá só (b)" é um **"dá" com restrição**: o código novo do C nasce em Java
21, mas os adaptadores que citam o Minecraft ficam em 52 até o caminho (a) funcionar.

A decisão 57 fala em "o código do Hoshiestar em Java 21". Este plano põe em 65 **só o código novo do C** (núcleos e,
com "dá", adaptadores). Fica em 52, nos três vereditos: (1) os ganchos que as classes do Minecraft chamam, porque essas
classes são compiladas pelo javac 8, que recusa citar classe 65 (§12.1); (2) o núcleo do Degrau B e o resto do
`hoshiestar.*` atual, pela decisão 51d (CRC igual). Passar o código antigo para 65 é trabalho à parte, depois do C, e
precisa de decisão do admin.

**Ramo "não dá", pergunta A5:** (i) o C nasce em 52 com javac 8, como hoje (recomendado: o desenho não precisa de API
do 21, e é o caminho já testado); ou (ii) pacote novo compilado com javac 21 `-source 8 -target 8` (bytecode 52 que
pode chamar `VarHandle`; roda no 21; dentro do jar: [NV]). A (ii) não depende do reobf novo, mas acrescenta um segundo
compilador ao build sem ganho que o C precise.

### 12.6 Resultado do passo 0 (2026-12-06, decisão 61)

**Veredito: "dá"** (os 6 itens passaram; relatórios `/srv/hoshie/investiga/java21-passo0.md` e `java21-passo0-boot.md`).
O que muda no texto acima, para os passos seguintes:
- **SpecialSource com ASM ≥ 9.9.1** (o 9.4 recusa a classe 65; o 9.8 do `buildSrc` citado na §12.2 **não foi testado**),
  sempre com `--live` (sem ele o campo herdado fica com o nome MCP, sem erro) e com o checador de nomes MCP no jar.
- **Nenhum gancho de correção (`ResolvedorDeGanchos`) no pacote 65**: o leitor ASM5 não lê classe 65 com classe aninhada
  e daria "gancho ausente" com motivo errado. Ganchos seguem em 52 (§12.5).
- **Item 3, critério de pares (vale para o passo 11):** o despejo do RFB varia entre boots iguais (classes carregadas ou
  não; DragonAPI alterna entre os estágios 065 e 068; saída do mixin Proxy muda). O critério passa a ser: **mesmo hash
  de saída depois de cada transformador, só nas classes em comum**, comparado com **dois** boots de controle.
- `build.sh` nesta máquina precisa de `--github-raw`; cópia de workspace precisa de `sed` nos caminhos absolutos de
  `eclipse/cauldron/build.gradle`.
- **Dono da parte de build do pacote 65** (o protótipo foi descartável): entra como **primeira parte do passo 4**
  (`implementador` Sonnet escreve, `revisor` Opus revisa): conjunto de fontes `hoshiestar.j21`, etapa javac 21 no
  `build.sh` (depois do reobf) e no `servidor/test.sh`, fachada 52 com o interruptor `hoshie.j21` (desligado = porta
  recusa ligar, com motivo), exclusão do prefixo em `CrucibleCoremodHook`, `CompiladorJ8` com prazo e variante 21
  (pendência 30). A parte do **SpecialSource** (adaptadores que citam o Minecraft) entra no **passo 5**.
- Jar de controle guardado fora do Git em `/srv/hoshie/jars/` (e o jar de cada passo aceito), para "CRC igual ao
  controle" e "mundo igual ao jar anterior".

## 13. Passos de implementação (item 7)

**Regras de todos os passos:**
- Cada passo passa nos testes dele antes do próximo. Testes isolados **só na JVM do Java 21** (decisão 57; o JDK 8 só
  compila). Servidor só em cópia de `scripts/prepare-test-env.sh`, parada com `stop`; `kill` só nos casos do `CLAUDE.md`.
- **Quem escreve (decisão 45 e `CLAUDE.md`):** código de concorrência = `implementador` com `model: claude-opus-5-5`,
  começando em esforço médio; código em volta (ganchos, adaptadores, config, comando, ferramentas) = `implementador`
  `claude-sonnet-5-5`; coleta = `coletor` `claude-haiku-5-5`. **Fable (`claude-fable-5-2`) só revisa.**
- **Escada:** reprovado pelo `revisor-concorrencia`, o Opus refaz em `high`; reprovado de novo, em `xhigh`; só
  reprovado no `xhigh` o Fable assume aquela peça. Cada subida vai ao registro de entregas do `PROGRESSO.md`.
- **Quem revisa nunca é quem escreveu.** Revisão que trate de risco de perder bloco, item ou entidade: `revisor` com
  esforço alto.
- **Todo passo:** CRC das 11 classes do núcleo do B igual ao jar de controle; `servidor/test.sh <workspace>` com saída 0
  (comando e saída como prova); com os recursos desligados, mundo igual ao jar anterior.
- Arquivos novos em `servidor/src/main/java/hoshiestar/porta/` e `.../gravacao/` (ou no pacote 65, se o passo 0 der
  "dá"), testes em `servidor/src/test/porta/`, patches em `servidor/patches/` com `// Hoshiestar`, doc em
  `servidor/src/docs/porta.md`.
- O tamanho é **estimativa**, feita a partir do Degrau B: 10.042 linhas em `hoshiestar/paralelo/` (núcleo de
  concorrência 2.117; classificação e guardas ~1.039; adiados e junção ~1.616), 12.770 linhas de teste Java e 10.703 de
  ferramentas em Python em `servidor/src/test/paralelo/` (11.269 contando todos os arquivos que não são `.java`) (`wc -l`
  [V], recontado na correção); calendário de 2026-11-26 a 2026-12-05, com as 24 h em
  blocos (registro de entregas). O tamanho de cada passo do B não foi medido (as inserções por commit da coleta contam
  só linhas de patch) [NV].

| # | O que entrega | Escreve → revisa | Testes | Pronto quando | Tamanho (estimativa) |
|---|---|---|---|---|---|
| 0 | **Java 21, sem código de produção** (§12): protótipo do pacote 65 numa cópia do workspace, com uma classe Java pura (caminho (b)) e uma que cita o Minecraft remapeada pelo SpecialSource (caminho (a)); build; boot na `base-68`; relatório `/srv/hoshie/investiga/java21-passo0.md` com veredito | `investigador` Opus `claude-opus-5-5` (alto); `testador` Sonnet `claude-sonnet-5-5` (médio) roda boot e cliente → `revisor` Opus (alto) confere o veredito | os 6 itens da §12.3 | veredito "dá", "dá só (b)" ou "não dá", cada item com prova; se "não dá", resposta do admin à A5 | 1,5 a 2,5 dias; protótipo e scripts de 150 a 400 linhas, descartáveis |
| 1 | **Levantamento que falta, sem código** (pode andar junto com o 0): (a) bytes finais de todos os métodos tocados (`CPS.loadChunk`, `originalLoadChunk`, `provideChunk`, `unloadQueuedChunks`, `CIP.callStage2`, `CW.loadChunk`/`chunkLoadPostProcess`/`regenerateChunk`, `ACL.saveChunk`/`addChunkToPending`/`writeNextIO`/`loadChunk__Async`/`chunkExists`, `RF.write`, `AnvilSaveHandler.flush`, `CraftServer.unloadWorld`, `VCHM.add`/`remove`, `GameRegistry.generateWorld`; a forma livre de `CPS.loadChunk`, `callStage2`, `CW.loadChunk(IIZ)`, `RF.write` e `flush` já foi vista no dump `srv52` e é refeita no jar final); (b) veredito por injeção e SHA-256 dos jars; (c) quem no modpack chama `regenerateChunk`, `loadChunk(x,z,false)`, `originalLoadChunk`, `ChunkIOExecutor.syncChunkLoad`, o `getSkipQueue` do AE ou a fachada (nome SRG e reflexão), e se algum código da etapa 1 (Hodgepodge, ChunkAPI) pede chunk; (d) ouvintes de `ChunkDataEvent.Load`/`Save` e se a Bellow (`loadEntities`) ou o NeoStates leem o mundo na etapa 2 (gatilho do R6); (e) onde medir por `IWorldGenerator` sem quebrar o `interceptIWG` da DragonAPI; (f) se DragonAPI/CoFH apanham exceção na população (E2); (g) como saber "o chunk estava no disco" para a quarentena (E3) sem ler por fora do Hodgepodge; (h) se a corrida principal × File IO Thread na mesma coordenada (coberta pelo §6.2 item 4) acontece; (i) por script que não imprime config, só ligado/desligado: `fixChunkLoadDuringSave`, `fixChunkSaveQueueRace`, `throttleChunkGeneration`, `enableOversizedChunk`, `loadChunkOnRequest`; (j) forma de `ACL.loadChunk` nos bytes finais (gancho do aninhado) e **todo `catch` que engole** (`Exception` ou `Throwable`) entre o pedido aninhado e o "vai publicar", e entre a porta e o chamador: no mínimo `EntityList.java:175`, `TileEntity.java:134`, `SimplePluginManager.java:523`, CPS:375 (regra da opção (b), §3.4); (k) se a versão da gravação pode andar junto do NBT sem mudar o `PendingChunk` (§6.2 item 2); (l) se as threads do agendador do Bukkit são `ThreadPoolExecutor` (regra A10) | `coletor` Haiku `claude-haiku-5-5` (baixo) coleta; `investigador` Opus (alto) conclui → `revisor` Opus (alto) | — | tabela com um veredito por injeção e por ouvinte; cada item "verificado" ou "não verificado"; lista de travas SHA-256 fechada | 0,5 a 1 dia; sem código |
| 2 | **Ferramentas de teste, só com `-D`.** `injetar`: falha de gravação **abaixo do `catch` de `RF.write`** (a `IOException` nasce dentro do `try` de RF:186-268) e erro de NBT; pedido aninhado da mesma coordenada (na etapa 2 e na geração); publicação dupla (`CW.loadChunk(x,z,false)` com o chunk na fila assíncrona; `regenerateChunk`); thread de fora pedindo carga (com e sem segurar trava que a principal quer: monitor e `ReentrantLock`; sem trava, com a principal presa em `Future.get` esperando essa thread); prazo vencendo com a fase do B rodando; exceções (a), (b) e (c) simuladas; gravação: v2 entrando com v1 em voo e v1 falhando depois, dois gravadores (parada), erro que não é `IOException` (cai em ACL:275), dimensão descarregando com entradas em "falhou"; chunk do disco corrompido (sem `Level`, sem `Sections`, bytes ruins); erro no terreno e na população. Montagens: chunks com entidades marcadas (nome único) e itens marcadores. Contagem offline de entidade por tipo e de UUID repetido (hoje `mundo_contar.py` conta item, inclusive item no chão; contagem de entidade por tipo e de UUID: não encontrei, [NV]). Defeitos da ferramenta do Degrau B (§16 item 4) | `implementador` Sonnet (médio) → `revisor` Opus (alto) | testes das próprias ferramentas | duas execuções desligadas, congeladas no mesmo tick, dão diferença zero em mundo, item e entidade; cada `injetar` provoca o efeito esperado **com a porta desligada** (prova que o teste enxerga o defeito de hoje) | 1 dia; 800 a 1.500 linhas (ferramenta e Python) |
| 3 | **Chaves, configuração por mundo, recusas, esqueleto do comando** (§8, §11): leitura das listas por nome ou número; raio de junção por mundo no **interior** do `Regionizador` (raio por índice de dimensão, mínimo 1) e na suspensão de `orcamento/Nucleo.java:653`; o observador fica com 3; campos `static final` | `implementador` Sonnet (médio) → `revisor` Opus (alto); a parte do raio também pelo `revisor-concorrencia` Fable `claude-fable-5-2` (alto), porque muda o mapa que o B lê | leitura do yml; cada recusa; nome inexistente só avisa; raio 1, 3, 4 e mundo inteiro dão o mapa esperado; seção desconhecida suspende as regiões no raio **do mundo** (1, 3 e 4), e a G2 do Classificador vê isso; teste de bytecode `static final` | desligado igual ao jar anterior (3 medianas, dentro do ruído do D-62); testes do orçamento e do paralelo verdes sem mudança | 0,5 a 1 dia; 300 a 500 linhas |
| 4 | **Núcleo da porta, sem Minecraft** (começa **depois do veredito do passo 0**: pacote 65 ou 52): registro por chunk (tipo com todos os estados, uso de 3, mais "pedido" e as marcas "com finally" e "erro aninhado"), dono da carga, pilha por thread mexida só nos `try/finally` dos invólucros, detecção de aninhado e cruzado, fila e dreno com posse atômica do pedido, espera em fatias com prazo só antes do começo, volta pela guarda do B (interface), recuo, regra A10 (interface "segura trava?"), exceções (a)/(b)/(c) por uma interface "quem é esta thread", bandeira de parada, cancelamento, rebaixamento, contadores | `implementador` Opus `claude-opus-5-5` (médio; escada) → `revisor-concorrencia` Fable (alto) | mundo falso, 10⁶ pedidos, 1 a 8 threads: cada carga executada uma vez e na thread certa; caminhos normais nunca vistos como aninhados (os 4 do achado da revisão); aninhado verdadeiro detectado na etapa 2 e na geração; órfã de exceção apanhada some no `finally` antes do próximo pedido; nenhuma thread espera a carga de outra; prazo só antes do começo, nunca carga dupla (tick longo); volta sempre pela guarda (falsa) do B, nunca com a fase (falsa) aberta; thread com monitor não entrega (A10, chave ligada no teste); recuo; bandeira de parada e rebaixamento acordam só os da fila; cancelamento antes e durante; nenhuma trava nossa segurada ao chamar o "jogo" falso (`ThreadMXBean`); os cenários dos modelos `HOrfa2` e `HPrazo2` (§23) viram testes; **bateria de mutações nova** (`mutacoes-porta.py`) | tudo verde; mutações todas pegas; revisão sem achado importante aberto | 1,5 a 2,5 dias; 900 a 1.700 linhas + 2.500 a 3.500 de teste |
| 5 | **Ganchos nos 4 caminhos e em `VCHM`, adaptadores do jogo, modo `contar`** (§5): linhas `// Hoshiestar` em CPS, CIP, CW, VCHM; os `try/finally` dos invólucros (`CPS.loadChunk`, `CW.loadChunk(IIZ)`, `callStage2`) que criam e tiram a entrada (§3.4); adaptadores no estilo de `orcamento/Jogo.java`; `estado`, `pilhas`, `quem` | `implementador` Sonnet (médio) → `revisor` Opus (alto: forma de bytecode e mods) e `revisor-concorrencia` Fable (alto: identidade de thread e ordem com as guardas do B) | **teste de bytecode com `javap`** das formas do R14 (um só `fire` depois do `astore_3`; `aload_3; areturn` no fim; `Chunk.populateChunk` dentro de `originalLoadChunk`; nenhum `astore`, `return` nem **entrada nova na tabela de exceções** nos métodos do R14; âncoras da DragonAPI intactas: primeira chamada a `shouldLoadSpawn` em `unloadQueuedChunks`, primeiro `invokestatic GameRegistry.generateWorld` em `populate`, primeira chamada de nome `generate` em `generateWorld` (comparação exata; se falha, a DragonAPI lança `NoSuchASMMethodInstructionException`); `RF.write` e `RF.getChunkDataInputStream` sem código de mod (`MixinRegionFile` do Hodgepodge excluído com Bukkit); o teste não casa por nome sintético do Mixin nem por SHA da classe final (mudam a cada boot); os `try/finally` só nos invólucros de forma livre); casos: aninhado, cruzado, publicação por cima, ramo `null` da CIP, `regenerateChunk`, thread de região chegando por fora | no modpack: desligado × `contar` = zero diferença; no log do boot, o reparo Akashic da DragonAPI e os mixins do Hodgepodge aplicados como no controle; 2 h de carga sintética em `contar` com os contadores registrados (é o dado que decide o resto); `hoshie porta quem 0 0` responde | 1 a 1,5 dia; 500 a 900 linhas + 15 a 25 linhas de patch |
| 6 | **Modo `principal`** (antes de ligá-lo, fechar a ressalva da decisão 66d, §3.3: acordar em massa duas threads do mesmo chunk; e provar no modpack a regra I14, volta que relê o mapa, decisão 66e): pontos de dreno no tick (MS), bandeira (c) no começo de `stopServer` (MS:566-587) e no caminho do reinício do Spigot (`RestartCommand.java:27`), entrada de `CW.loadChunk` com dreno; volta pela guarda do B nos caminhos de CPS e de CW (§3.3); recuo; regra A10 se o admin aceitar; regra do boot (§3.3) | `implementador` Opus (médio; escada) → `revisor-concorrencia` Fable (alto) e `revisor` Opus (alto: mundo) | os do passo 4 repetidos com os adaptadores reais | no modpack: `injetar` thread de fora → carga roda na principal; com monitor (`synchronized`) que a principal quer → com a A10 ligada, a thread não entrega, carrega sozinha, contador e pilhas, servidor não trava; com `ReentrantLock` → o resíduo do risco 15 aparece (só com tempo limite no teste e pilhas no log), registrado; sem trava, com a principal em `Future.get` → prazo vence, **parada da principal por pedido medida** e, com o recuo, só o primeiro pedido paga o prazo; prazo vencendo com a fase do B rodando → a carga de fora espera a fase acabar (contador do B de carga na fase em zero); `stop` e SIGTERM (caso (a) do `CLAUDE.md`) com pedidos esperando → parada limpa e mundo salvo; dreno nunca com a fase do B rodando (paralelo ligado em `paralelo` junto); pedido de fora durante o boot não espera (regra do boot); `injetar` reinício pelo vigia com pedido esperando → acorda e roda | 1 a 1,5 dia; 250 a 500 linhas + ~10 linhas de patch |
| 7 | **Modo `corrigir`**: aninhado conforme a resposta A1 (erro como `Error`, marca no "vai publicar"); publicação por cima recusada em `callStage2` e `chunkLoadPostProcess`, com o **ponto de troca** em `CPS.loadChunk` logo depois de CPS:199 (§3.5); `regenerateChunk` como troca explícita; decisão de gerar fora da principal contada (R10) | `implementador` Opus (médio; escada) → `revisor-concorrencia` Fable (alto) e `revisor` Opus (alto: conservação) | casos isolados de cada opção (a)/(b); objeto descartado nunca recebeu `onChunkLoad`; **o objeto devolvido a quem pediu é o do mapa** em cada caminho (síncrono com o ponto de troca, assíncrono, CW); o erro da opção (b) passa pelo `catch (Exception)` de tile; o de entidade vira `ReportedException` (`Entity.java:1749`) e é engolido em `EntityList.java:175`; esse, o de `Entity.java:1660` e o engolido por `catch (Throwable)` são pegos no "vai publicar" | no modpack, com cada `injetar` do passo 2: **conservação de bloco, item e entidade** (nenhuma entidade em dobro, nenhum UUID repetido, nenhum bloco perdido), inclusive depois de `stop` e religar; `regenerateChunk` deixa um objeto só e o velho recebe `onChunkUnload` | 1 a 2 dias; 300 a 600 linhas |
| 8 | **Gravação que falha** (§6), passo próprio | `implementador` Opus (médio; escada) → `revisor-concorrencia` Fable (alto: ordem "falhou" × pendentes × em voo, regra 1) e `revisor` Opus (alto: perda) | isolado com um ACL falso e o código dos 3 mixins simulado: v1 falha, v2 entra, a carga lê v2; **v2 entra com v1 em voo e v1 falha depois** (carga e disco com v2); **dois gravadores** (parada, com a tentativa final) e um segundo gravador na principal (`saveChunkData` chamado por teste, como faria um plugin); **corrida sem falha** (v1 lenta, v2 grava antes: disco com v2); v1 e v2 falham (fica v2); v1 falha e nada mais entra, a carga lê v1; erro que não é `IOException` (ACL:275) também entra em "falhou"; tentativa final nunca grava velha por cima de nova; falha permanente: `while (writeNextIO())` acaba; `chunkExists` diz "existe" para entrada em "falhou"; limite de memória só avisa; os cenários do modelo `HFalhou2` (§23) viram testes | no modpack: `injetar` falha abaixo do `catch` de `RF.write` → chunk descarregado e carregado de novo volta com o dado novo; `stop` com falha permanente → parada acaba dentro do orçamento total, arquivo à parte escrito e listado no boot seguinte; **dimensão que descarrega sozinha com entradas em "falhou"** → tentativa e arquivo à parte, nada calado; desligado = mesmo efeito de hoje (prova o teste) | 1,5 a 2,5 dias; 400 a 800 linhas + 20 a 35 linhas de patch |
| 9 | **Erro de geração e de leitura** (§7): quarentena de chunk do disco que falhou na leitura; contexto no relatório de E1/E2 | a marca "leitura falhou" que passa de uma thread para outra (E/S ou principal → File IO Thread ou `saveExtraData`, perto do mapa "falhou") é código de concorrência: `implementador` Opus `claude-opus-5-5` (médio; escada); o resto (cópia dos bytes, relatório, chave) `implementador` Sonnet (médio) → `revisor-concorrencia` Fable (alto: a marca e a ordem com a gravação) e `revisor` Opus (alto: perda) | quarentena com bytes iguais aos do disco antes; `parar` recusa gerar; marca criada numa thread e usada noutra, com a gravação da §6 ligada e desligada | no modpack: chunk corrompido montado → quarentena com os bytes velhos, aviso no log, mundo segue; `injetar` erro no terreno → relatório com mundo, chunk, gerador e quem pediu, parada limpa | 0,5 a 1 dia; 250 a 500 linhas |
| 10 | **Medição e ganchos para depois** (R5, R7; §17): tempo por `IWorldGenerator` em `GameRegistry.generateWorld` (patch no fork): chamada `void` antes de `generator.generate(...)` (GameRegistry.java:137, recebe o gerador) e outra depois (linha 139), com nomes diferentes de `generate`, sem `return` nem `try/finally` novos; exceção do gerador fecha a medição no próximo "antes" ou no "pronto" da porta; cascata, os 4 orçamentos (Hodgepodge, Mirai, Bellow, NeoStates) só medidos; contexto de geração com a janela de escrita como **parâmetro sem uso**; eventos da porta ao observador | `implementador` Sonnet (médio) → `revisor` Opus (alto) | medição desligada não muda bytecode quente; contexto não muda comportamento | no modpack: relatório de tempo por gerador e de cascata numa exploração sintética; desligado × ligado = zero diferença de mundo | 1 dia; 300 a 600 linhas |
| 11 | **Testes do §14, 24 h em blocos, sem regressão, relatório** (`docs/14-relatorio-degrau-c.md`); `porta.md`; frase do `docs/02` (§3.6 item 4); `DIAGNOSTICO.md` e `PROGRESSO.md` | `testador` Sonnet (médio) executa; `investigador` Opus (alto) julga e escreve → `revisor` Opus (alto) e `revisor-concorrencia` Fable **novo** (alto) faz a revisão final do conjunto | — | §15 | 3 a 5 dias de calendário (as 24 h dependem dos reinícios do container, decisão 53) |

**Total estimado do C:** de 3.200 a 6.100 linhas de produção (soma da coluna, passos 3 a 10) e de 4.500 a 9.000 de
teste e ferramenta; de 12 a 20 dias de calendário (passos 0, 1, 2 e 3 juntos; o 4 depois do veredito do 0; do 5 ao 11
em fila). É menos código que o Degrau B (10.042 linhas), porque a porta não tem fase, barreira nem classificação; o
risco está nos caminhos de falha, não no volume. **Estimativa, não medição.**

**Nota "dá / não dá" por passo:**
- Passos 0 e 1: iguais nos dois ramos.
- Passo 2: igual (ferramentas são 52 ou Python).
- Passo 3: igual (config e `Regionizador` ficam em 52; o `Regionizador` é código revisado do Degrau A, fora do núcleo do B).
- Passo 4: **dá** ou **dá só (b)** = pacote 65, pode usar `VarHandle` e `StackWalker`, bateria de mutações com javac 21;
  **não dá** = 52, javac 8, mutações como as do B. Por isso o passo 4 só começa depois do veredito.
- Passo 5: ganchos em 52 nos três casos; adaptadores em 65 só com **dá** (caminho (a)); com **dá** ou **dá só (b)**, a
  fachada 52 e o registro da implementação 65 entram aqui.
- Passos 6 a 9: com **dá** ou **dá só (b)**, a lógica nova vai para o pacote 65 e só a ligação fica em 52 (com **dá**,
  também os adaptadores); no **não dá**, tudo 52.
- Passo 8: núcleo do mapa "falhou" no pacote 65 se **dá**; as linhas de patch no ACL e no RF são 52 nos dois ramos.
- Passos 9 a 11: iguais; no **dá**, o passo 11 confere também o item 3 da §12.3 no jar final.

## 14. Testes obrigatórios no modpack

Todo número daqui é **indicação de carga sintética**, não medição de produção (decisões 30 e 51b). Cópia de teste com
a lista TEOF-6.8 (`/srv/hoshie/base-68` como base, preparada por `scripts/prepare-test-env.sh`).

1. **Diferencial.** Mesmo mundo salvo; D1 e D2 desligados; C `contar`; P `principal`; X `corrigir`; todos congelados
   no mesmo tick; `mundo_comparar.py` com `--baseline D2`. Esperado: C = D1; P = D1 (a carga só muda de thread); X = D1
   quando nenhum `injetar` está ligado.
2. **Conservação de bloco, item e entidade.** Método da Etapa 2.5 (`b_roteiro.py`, `mundo_contar.py`, livro-caixa do
   Mekanism) mais a contagem de entidade por tipo e de UUID repetido (passo 2). Com cada `injetar` do passo 2 em
   `corrigir`: diferença zero, inclusive depois de `stop` e religar. Com a porta desligada, os mesmos `injetar` **mostram**
   o defeito (prova que o teste enxerga).
3. **Gravação que falha.** Falha abaixo do `catch` de `RF.write`: dado novo preservado depois de descarregar e carregar;
   falha permanente: `stop` acaba dentro do orçamento total, arquivo à parte listado no boot seguinte; nenhuma versão
   velha por cima de uma nova, nas duas ordens (v1 falha e depois v2 entra; v2 entra com v1 em voo e v1 falha depois);
   dimensão que descarrega sozinha com entradas em "falhou" não perde nada calada.
4. **Threads e parada.** Thread de fora pedindo carga em laço (simula plugin assíncrono); thread de fora segurando trava
   que a principal quer; principal presa em `Future.get` esperando a thread de fora (mede a parada da principal por
   pedido); exceções (a) e (b) simuladas; `stop`; SIGTERM com a parada ligada e pedidos esperando (caso (a)
   do `CLAUDE.md`, registrado); vigia do Spigot com prazo reduzido. Em todos: a JVM sai, o mundo religa, a conservação
   fecha, nenhum pedido preso.
5. **Junto com o Degrau B.** `paralelo.modo: paralelo` com a onda 1 e a porta em `corrigir`: contadores do B em zero
   (violações, pedidos delegados, cargas na fase), dreno nunca com a fase rodando, prazo vencendo com a fase rodando não
   solta carga de fora na fase, `injetar carregar` do B ainda vira violação com a operação na thread do servidor. Roda com
   raio 1 e raio 4 no mundo do paralelo, além do 3.
6. **Exploração.** 3 a 8 andarilhos (`bot_anda.py`) gerando chunk novo em mundos com raio diferente (§8): contadores da
   porta registrados; tempo por gerador e cascata (passo 10); custo da porta medido por JFR (`jcmd <pid> JFR.start ...
   filename=...`).
7. **Sem regressão.** Tudo desligado: 3 medianas de 5 min contra o jar anterior, dentro do ruído (D-62); diferencial
   desligado × jar anterior no mesmo nível de D1 × D2.
8. **24 h em blocos** (decisão 53): carga sintética + andarilhos + porta em `corrigir` + gravação ligada; conservação e
   `estado` a cada 2 h; sem exceção nossa, sem crash, sem deadlock, sem vazamento. Se o ambiente deixar, uma JVM viva por
   24 h (§16 item 7).

## 15. Critério de pronto do Degrau C

- `servidor/test.sh` com saída 0 na JVM do 21 (comando e saída como prova); baterias de mutação da porta e da gravação
  com todas as mutações pegas; CRC das 11 classes do núcleo do B igual ao jar de controle.
- Revisões de concorrência dos passos 3 (raio), 4, 5, 6, 7, 8 e 9 e a final do passo 11 sem achado importante aberto.
- Testes 1 a 8 da §14 passando; nenhum `kill` fora dos casos do `CLAUDE.md`; jar reconstruído do zero.
- Passo 0 com veredito registrado; se "dá", o jar final passa no item 3 da §12.3.
- `docs/14-relatorio-degrau-c.md`, `servidor/src/docs/porta.md`, frase do `docs/02-arquitetura.md` (§3.6 item 4),
  `DIAGNOSTICO.md` e `PROGRESSO.md` atualizados. O relatório diz com clareza que o ganho de tempo no tick normal é pequeno
  e que o valor do C é segurança do mundo e preparo da #11.

## 16. Pendências do Degrau B que o C resolve (item 4)

Os 10 itens do `docs/10-relatorio-degrau-b.md` §10:

| # | Pendência | Entra no C? | Por quê |
|---|---|---|---|
| 1 | 22g (duas threads em código de tile ao mesmo tempo, JFR) | não | é da fase paralela; o C não mexe na fase nem libera classe |
| 2 | Teste com fluxo contínuo de item; N2; m5 | não | só vale ao liberar classe que mova item ou segure trava; o C não libera classe |
| 3 | Marcadores por região a cada tick | não | da fase paralela (decisão 47) |
| 4 | Defeitos da ferramenta de teste (detector de "exceção nossa" conta quadros do vigia; conferência de visão rígida no chunk (0,0); ligar o JFR junto com a JVM; menores da ferramenta de blocos e de heap) | **sim, passo 2** | os testes do C usam a mesma ferramenta e a mesma carga; o falso positivo e a visão rígida atrapalhariam |
| 5 | Menores de concorrência aceitos (m-B, m-D, m-F, m-A, M8) | não | o C não mexe no portão nem na dispensa de 1 s. A thread de fora espera a porta só **depois** do portão do B, com a fase fechada, e **toda volta ao "carrega ela mesma" passa de novo pela guarda do B** (§3.3), então a espera na porta não cria carga de fora dentro da fase. O m-B (`docs/10` §4.2: escrita de fora parada mais de 1 s entre a guarda e a lista dá violação falsa) não piora **se** a volta renova a hora anotada pela guarda (`GanchosAdiados.java:357-358`) [D]: a espera na porta fica antes da guarda repassada, não entre ela e a lista. Quando a principal executa o pedido, a thread de fora não escreve nada. O passo 6 confere com o `revisor-concorrencia` |
| 6 | Menores das revisões (M1 a M10, m2/m4/m5/m6, pendência 22) | não, com uma conferência | o 22c "versão do mapa só incrementa antes da mudança" não muda: a porta não usa a versão; o passo 5 confere que publicar pela porta mantém o incremento |
| 7 | Uma JVM viva por 24 h | tentativa no passo 11 | depende do ambiente (o container reinicia); se não der, blocos (decisão 53) e a pendência segue |
| 8 | Causas em aberto do teste 8 | **em parte, passo 5** | "quem pede o chunk (0,0)" sai do registro da porta (`hoshie porta quem 0 0`). As outras (controle com minério sobrando, fases sem conferência, `JFR.start` e tick lento) são do paralelo e da ferramenta; o `JFR.start` junto com a JVM entra pelo item 4 |
| 9 | Jar igual bit a bit | não | opcional; o critério do passo 0 compara o CRC das classes soltas, não o jar inteiro |
| 10 | Ligar em produção | não | decisão do admin; sem teste em produção antes do 1.0 (51b) |

Pendências do `PROGRESSO.md`:
- **22** (c, d, e, f, g): como os itens 1, 2, 5 e 6 acima. Do 22f entra só "ChunkAPI no estágio 1 da carga assíncrona"
  (passo 1, item (a)). O 22d (modo completo do núcleo e mutações à mão) não precisa rodar, porque o núcleo não muda; o CRC
  igual prova isso.
- **29** (`RconThreadingFix` do Hodgepodge): não entra (não é chunk).
- **30** (sobras da etapa Java 21): entra no passo 0 se der "dá" (o compilador de teste ganha prazo e variante 21); se
  "não dá", segue como está.
- **31**: (a) gravação que falha → §6 e passo 8; (d) erro de geração → §7 e passo 9; (e) ressalvas → §3.6; (b) SaveRelief
  e (c) valores de `config/` ficam com o admin (58e).
- **32** (rever "só na principal" depois do 1.0): o registro guarda a thread que executa e a regra "quem pode executar
  aqui?" fica num lugar só (§17), para a revisão não exigir caçar `Thread == principal` no código.

## 17. O que o C deixa aberto para depois do 1.0 (item 6)

**Geração em paralelo (issue #11; decisão 43)** [D, pré-desenho §F.1]:
- **Um só ponto de publicação** (§5). A 43a ("só entra no mapa quando fica pronto") passa a ser mover a publicação para
  depois da população, sem caçar caminhos de novo.
- **Tipo de estado completo** no registro (pedido, lendo, gerando terreno, terreno, populando, populado, com luz,
  publicado, descarregando); o C usa 3 (Q6).
- **A regra "quem pode executar aqui?" num lugar só**, com o registro guardando a thread que executa (pendência 32).
- **Cancelamento na interface** (o C já usa, §3.3). Prioridade **não** entra no C (seria campo sem uso, código de etapa
  futura); a interface do pedido aceita campo novo sem mudar quem chama.
- **Contexto de geração** em volta de `populate`, populadores, `generateWorld`, `recreateStructures` e a retrogeração da
  DragonAPI, com ponto por `IWorldGenerator` e **janela de escrita como parâmetro** (R5), sem uso no C (passo 10).
- **Lista de motivos "pode descarregar?"** em texto, extensível (Q4a).
- **Medição** por gerador, cascata e os 4 orçamentos (R7).
- Nenhum `Thread == principal` espalhado, nenhuma conta de seção nova (`>> 8`) fora da API do `Mapa`.

**Issues #6 a #10** (títulos e textos lidos na coleta, `plano-c-coleta.md` §1):

| Issue | O que o C não pode atrapalhar |
|---|---|
| #6 paralelo dentro da região (leitura do começo do tick, aplicação na junção) | publicar e tirar do mapa **só** em ponto em série, nunca com a fase rodando; manter a versão do mapa do B |
| #7 regiões que se ajustam pela carga | usar só a API do `Mapa`; o raio por mundo (§8) já é parâmetro, não constante |
| #8 redes numa thread própria | motivos de "pode descarregar?" extensíveis (ex.: "rede usando") |
| #9 modo econômico com chunkloader | a lista de motivos "pode descarregar?" é extensível (Q4a) e o tipo do registro aceita campo novo sem mudar quem chama; o campo "por que está carregado" **não** é criado no C (sem R nem Q que o peça) |
| #10 aprender quais tiles são seguros | o observador (CPS:264) continua e recebe da porta quem pediu cada carga |

**Isolamento de crash por região:** **nenhuma das issues #6 a #10 trata disso** (textos lidos na coleta). Não inventei
ligação. O que o C já faz nessa direção: falha do nosso código rebaixa só o mundo afetado para `contar` (§10). O erro de
geração (E1) continua parando o servidor inteiro, como hoje e como a 58d pede. Pergunta A6 na §21.

**Issue #15 (decisão 59c):** o isolamento de crash por região é ideia nova, para depois do 1.0. O C **não fecha essa
porta**: deve existir **um ponto único onde o erro do tick de uma região é apanhado** (hoje: as capturas
`Trabalhador.java:143` e `:86`, `Ordenada.java:92`, `Juncao.java:164` e `:195` só guardam o erro como `Juncao.Falha`; a
decisão é uma só, em `OrdenadaJogo.veredito` → `Juncao.decidir`, `OrdenadaJogo.java:462-486`, lançada em
`GanchosParalelo.java:313`; o erro de operação delegada volta à thread de região como o mesmo objeto,
`Barreira.java:528/782`, e `Barreira.java:792` também relança o mesmo objeto). Regra para o C: nenhum passo cria um
segundo lugar que apanhe erro do tick de região; o que a porta e a gravação lançam dentro do tick de região passa por
esse mesmo ponto. O passo 1 conferiu: a decisão é única, a captura não (5 lugares); ficou a opção 1 (decisão 63, provisória;
núcleo do B intocado pela 51d).

## 18. Riscos (item 8)

| # | Risco | Efeito se acontecer | O que o plano faz |
|---|---|---|---|
| 1 | Mudar a forma de um método que um mod casa (R14) | boot cai com erro fatal ou o mod desliga em silêncio (qual dos dois em cada caso: [NV]) | só chamadas `void`; teste `javap` das formas; checagem do log do boot (reparo Akashic, Hodgepodge); travas SHA-256 |
| 2 | Thread de fora esperando a principal enquanto a principal espera essa thread | servidor travado, ou chunk carregado duas vezes se o prazo soltar um pedido já começado | prazo só antes do começo, com posse atômica do pedido; thread com trava não entrega (A10); nenhuma thread espera a carga de outra (§3.5); `injetar` no passo 6; modelo `HPrazo2` |
| 3 | Opção (a) do aninhado (devolver objeto em construção) põe entidade em dobro | duplicação de entidade ou item | só no `corrigir`, só depois do teste de conservação do passo 7; se falhar, opção (b) |
| 4 | Opção (b) na geração para o servidor | parada com relatório em produção | só no `corrigir`; decide-se com os números do `contar` (passo 5); o mundo é salvo e nada se perde; pergunta A1 |
| 5 | Ordem "falhou" × "em voo" × pendentes na gravação | versão velha lida depois da nova (volta no tempo) | versão por coordenada; entrada em "falhou" só da mais nova; velha nunca grava por cima de nova (§6.2 itens 2 a 6); modelo `HFalhou2`; revisão Fable com esse ponto obrigatório |
| 6 | Disco falhando por muito tempo | mapa "falhou" cresce; arquivo à parte também falha | limite com aviso alto; log lista os chunks; nada descartado |
| 7 | Corrida que já existe: principal × File IO Thread gravando a mesma coordenada | versão velha no disco [D] | coberta pelo item 4 da §6.2 (conferência de versão dentro do monitor do `RegionFile`); passo 1 (h) confere se acontece |
| 8 | Quarentena não saber "estava no disco" sem ler por fora do Hodgepodge | quarentena falha em silêncio | passo 1 (g) acha o ponto; teste com chunk corrompido montado |
| 9 | Raio por mundo muda o mapa que o B lê | região menor encostando em chunk ativo de outra | mínimo 1; revisão de concorrência no passo 3; teste 5 da §14 |
| 10 | Classe 65 com exclusão dos transformadores | `IllegalAccessError` (nestmate), transformador do RFB fazendo algo inesperado com classe excluída [NV] | critério da §12.3; classe que não carrega = recurso recusa ligar |
| 11 | Carga sintética não cobre plugin assíncrono real, nem quem chama `regenerateChunk` ou `loadChunk(x,z,false)` | defeito só aparece em produção | passo 1 (c) procura nos bytes finais; `injetar` simula; `contar` primeiro; **sem teste em produção antes do 1.0** (51b) |
| 12 | Valores de `config/` do Hodgepodge desconhecidos (admin, 58e) | a proteção de carga durante a gravação pode estar desligada | mixins vistos nos bytes finais; passo 1 (i) por script que só diz ligado/desligado |
| 13 | Exceções (a) e (b) já mexem hoje em estruturas sem trava (`AE.tasks`, `loadingChunks`) | corrida de hoje continua | registrada (§4); a porta não piora; o modo `principal` tira as outras threads |
| 14 | Custo da porta no caminho de carga | tick mais lento | a entrada só roda quando o chunk **não** está no mapa (depois da leitura do mapa); `VCHM.add` só na publicação; medido por JFR no passo 5 e no teste 6 |
| 15 | Thread de fora segura uma trava que a regra A10 não vê (`ReentrantLock`, trava de leitura e escrita, semáforo, condição) e a carga começada na principal precisa dela (no modelo, cenário 1b, travou) | servidor travado (resíduo da §3.3) | log alto de trava provável com as duas pilhas; passo 1 (c) e o `contar` mostram quem pede de fora; o vigia despeja pilhas; sem saída segura, registrado |
| 16 | Principal esperando a thread de fora (`Future.get`) paga o prazo por pedido | tick parado até `porta.prazo_ms` | recuo por thread (`porta.recuo_s`); parada medida no passo 6; valor do prazo pelos números do `contar` |
| 17 | Erro da opção (b) engolido por `catch (Throwable)` de mod ou do Bukkit | entidade ou tile some e o chunk é gravado sem ela | erro é `Error`; marca conferida no "vai publicar", que lança de novo antes de publicar; passo 1 (j) e passo 5 listam os `catch` |
| 18 | Dimensão descarregada com entradas em "falhou" | dado novo perdido calado | tentativa final e arquivo à parte também na descarga de dimensão (§6.2 item 8) |
| 19 | Regra A10 não aceita pelo admin | volta o caso que trava (thread com trava esperando a principal, cenário 1 do modelo do revisor) | sem A10, o passo 6 mantém "depois do começo, espera o fim" (nunca carga dupla) e o risco de travar fica registrado, com o `injetar` do passo 2 mostrando o efeito; decisão do admin (A10) |

## 19. O que fica fora do Degrau C

- Geração em paralelo (issue #11) e os 10 consertos globais que ela pede (`IntCache`, `BiomeDecorator`, `fallInstantly`,
  peças de stronghold e fortaleza e outros, `docs/12` §6.1).
- Luz (Q8, R17): nada muda.
- Descarga em etapas (Q4b) e qualquer mudança no fluxo de descarga.
- Trocar ou desligar o agendador do Hodgepodge (Q5).
- Tamanho de seção por mundo, salvo resposta do admin à A3.
- Paralelo em mais de uma dimensão.
- Carga executada pela região (pendência 32, depois do 1.0).
- Gravação por cima no mesmo setor (RF:208-210), salvo resposta à A7.
- Manter na memória o chunk cuja gravação falhou **antes** da fila (`saveChunk`), salvo resposta à A8: no C só conta e
  registra.
- Troca dos pontos quentes do núcleo do B pelas APIs do Java 21 (51d).
- `config/` de produção e SaveRelief (58e).
- Issues #6 a #10 e isolamento de crash por região (A6).
- `RconThreadingFix` (pendência 29).

## 20. Estimativa de tamanho (resumo)

Por passo, na coluna "Tamanho" da §13. Total: de 3.200 a 6.100 linhas de produção, de 4.500 a 9.000 de teste e
ferramenta, de 12 a 20 dias de calendário (passos 0, 1, 2 e 3 juntos; o 4 depois do veredito do 0; do 5 ao 11 em fila).
Subiu em relação à primeira versão por causa das correções da revisão (passos 0, 4, 6, 8 e 9). Base: o Degrau B (10.042 linhas de
produção em `paralelo/`, 2026-11-26 a 2026-12-05). **Estimativa, não medição;** o tamanho por passo do B é [NV].

## 21. Decisões

**Do coordenador (reversíveis; registrar no `PROGRESSO.md`):** três modos e o padrão `contar`; nomes das chaves e
padrões da §11; pontos de dreno no começo e no fim do tick; entrada "pedido"/"carregando" com `try/finally` nos
invólucros de forma livre e limpeza pela própria thread (§3.4); posse atômica do pedido, prazo só antes do começo, volta
pela guarda do B e recuo (§3.3); ponto de troca depois de CPS:199 (§3.5); erro da opção (b) como `Error` com marca no
"vai publicar"; M1 com versão por coordenada e tentativa final também na descarga de dimensão (§6.2); a ordem dos passos;
quem escreve e quem revisa cada passo. Tudo atrás de `porta.ligado: false` e `gravacao.ligado: false`, sem mudar
formato de mundo nem classe base.

**Respondidas pelo admin na decisão 59 (2026-12-06):** A1, A2, A4, A5, A7, A8, A9 = recomendação; A3 = raio por mundo, seção fixa, sem passo 3b; A6 = issue #15 depois do 1.0, com um ponto único onde o erro do tick de uma região é apanhado; A10 = opção (i), pode ligar.

**Para o admin (perguntas que voltam; cada uma com recomendação; o passo afetado diz o que faz em cada resposta):**

| # | Pergunta | Opções | Recomendação | Passo afetado |
|---|---|---|---|---|
| A1 | Pedido aninhado da mesma coordenada, no `corrigir` | etapa 2: (a) devolver o objeto em construção, (b) erro (um `Error`, com marca conferida no "vai publicar", §3.4); geração: (b) erro (para o servidor pelo caminho de erro de geração), (c) seguir como hoje e contar | etapa 2: (a), se passar no teste de conservação de entidade; carga por `safeLoadChunk`: (a) se o passo 1 deixar, senão (c), **nunca (b)** (o `catch` de CPS:375 transformaria o erro em geração por cima); geração: (b). Chunk vazio recusado (perde bloco). Decidir depois de ver os números do `contar` | 7 |
| A2 | Mecanismo das exceções e espera de thread de fora | (i) reaproveitar a `Barreira` (núcleo do B; exige mudar classe revisada); (ii) mecanismo próprio. Espera: sem prazo (regra do B) ou com prazo que volta ao comportamento de hoje. Pedido cruzado: quem pede espera ou segue e conta | (ii); prazo **só antes de a principal começar**, com posse atômica do pedido, volta **sempre pela guarda do B** e recuo por thread; depois do começo, espera o fim; nenhuma thread espera a carga de outra. Pede também o aval do `revisor-concorrencia` | 4, 6 |
| A3 | "Tamanho de região por mundo" | raio de junção por mundo (mínimo 1) + mundo inteiro; ou também tamanho da seção (passo 3b, mexe em 12 linhas, 5 delas em código revisado do B, e repete os testes do B). Nome do mundo ou número da dimensão; formato da chave | raio por mundo; seção fixa; aceitar nome ou número numa lista em texto | 3 |
| A4 | Erro de geração e de leitura | E1/E2: parar (como hoje) ou engolir e seguir; E3: quarentena e seguir, ou parar, ou como hoje | E1/E2 como hoje (parar, com contexto no relatório); E3 com quarentena como padrão | 9 |
| A5 | Passo 0 com "não dá" | (i) javac 8, bytecode 52; (ii) pacote novo com javac 21 `-source 8 -target 8` | (i) | 4, 6, 7, 8 |
| A6 | "Isolamento de crash por região" | nenhuma das issues #6 a #10 trata disso. É uma ideia nova para registrar como issue, ou o pedido quis dizer outra coisa? | registrar como issue nova depois do 1.0, se for ideia nova | nenhum passo do C |
| A7 | Gravação por cima no mesmo setor (RF:208-210) | consertar no C (gravar sempre em setor novo e só depois trocar o endereço; o arquivo cresce mais) ou depois | depois do 1.0, com desenho próprio; a proteção hoje é o backup do servidor | fora do C |
| A8 | Perda antes da fila (`saveChunk` com erro) | no C só contar e registrar; ou não deixar o chunk sair do mapa quando a gravação dele falhou (muda o fluxo de descarga, contra a Q4a) | só contar e registrar no C | 8 |
| A9 | Formato do arquivo à parte da gravação que falhou | um NBT comprimido por chunk numa pasta por mundo; ou um `.mca` à parte | um NBT por chunk (fácil de restaurar um a um) | 8 |
| A10 | Thread de fora que segura trava (achado da revisão de concorrência) | (i) alargar a exceção (b): thread de fora que segura algum **monitor** (`ThreadMXBean`, só monitores; ~60 µs por consulta no modelo) carrega ela mesma, como hoje, pela guarda do B, e conta; (ii) manter só as 3 exceções da decisão 58a e aceitar o risco de travar quando um ouvinte da carga quer a trava dessa thread; (iii) deixar o prazo soltar também pedido já começado (carga dupla: recusado); (iv) olhar também os sincronizadores (`ReentrantLock`): recusado, a JVM percorre o heap (1,5 s por consulta com 3,2 GB, medido em modelo); (v) **saída por erro** (reconferência): só na fatia vencida, se a principal está presa numa trava desta thread, a thread de fora sai com erro sem carregar; cobre monitor e `ReentrantLock` em `try/finally`, sem custo por pedido; o plugin recebe erro | **(i)**: tira o caso que trava com `synchronized`, sem carga dupla, a custo baixo; **não** cobre `ReentrantLock` e parecidos (risco 15, que fica nos dois casos). Muda a letra da 58a (3 exceções viram 3 + esta), por isso volta ao admin. Até a resposta, o passo 4 escreve a regra atrás de `porta.trava_nao_entrega: false` e o passo 6 só a liga com o "sim" | 4, 6 |

## 22. Não verificado, e o que conferi

**Conferi neste plano** (comandos no fonte do fork, só leitura): `RegionFile.write` engole a `IOException` (RF:186,
:267-268) e grava por cima com o mesmo número de setores (RF:208-210); `VCHM.add` não confere ocupação (VCHM:52-58),
`remove` em VCHM:72; `CW.regenerateChunk` (CW:232-249) chama `unloadChunk` (CW:214-229), que só põe na fila, e publica
pelo `chunkLoadPostProcess` (CW:299-302); `CW.loadChunk(x,z,false)` lê do disco e publica (CW:278-296, `chunksToUnload`
em CW:285); `CPS.loadChunk` (CPS:174-215) e o ramo de geração com relatório de crash (CPS:244-256); `loadingChunks` só
avisa (CPS:225-229); `populate` sem `catch` e com `func_150809_p` antes (CPS:421-467; `Chunk.java:1525-1527`); a descarga
chama `onChunkUnload` e depois `safeSaveChunk` sem conferir mudança (CPS:553-554); `saveChunk` engole erro antes da fila
(ACL:200-227); `writeNextIO` (ACL:253-282); `saveExtraData` (ACL:295-301); leitura que falha vira `null` (CIP:18-33;
ACL:150-162) e o ramo `null` gera (CIP:37-40); ganchos de parada em MS:566-587; `CrucibleCoremodHook.java:11,24`;
`safeLoadChunk` apanha qualquer `Exception` e devolve `null` (CPS:347-379), com `loadEntities` e `ChunkDataEvent.Load` dentro de `ACL.loadChunk` (ACL:85-97); `callStage2` sem `catch` em volta (AE:169-200); `return` calado de chunk grande demais (RF:199-205); a regra de parada do B também em `RestartCommand.java:27`; tamanhos de `hoshiestar/paralelo/` e dos testes (`wc -l`); a lista `NUCLEO` (`mutacoes-nucleo.py:26`); o texto das
issues #6 a #11 (na coleta); a frase do `docs/02-arquitetura.md:265`; a linha do item 17 em `estudo2-moonrise.md:193`.

**Conferi na correção depois da revisão** (só leitura): `callStage2` é `void` (CIP:36) e o objeto da etapa 1 volta pelo
AE (AE:166, AE:338-346) até CPS:199/214; `syncChunkLoad` só é chamado em CPS:199 no fork (grep); `callStage3` só roda o
`Runnable` (CIP:79-80); `catch (Exception)` que anula entidade e tile (`EntityList.java:164-181`, `TileEntity.java:128-141`);
`fireEvent` do Bukkit apanha `Throwable` (`SimplePluginManager.java:523`); `EventBus.post` do Forge relança
(`EventBus.java:169-173`); `addChunkToPending`, `writeNextIO`, `writeChunkNBTTags` e `saveExtraData` (ACL:229-301);
`RF.write` (RF:186-270) e `RF.close` sem `synchronized` (RF:303-307); `AnvilSaveHandler.flush` (:51-63); laço de `flush`
da parada (MS:625-630); descarga de dimensão (CPS:570-577; `CraftServer.unloadWorld`, CS:971-1008); bytes finais do dump
`srv52` (`javap`) de `CPS.loadChunk(II,Runnable)`, `CIP.callStage2`, `CW.loadChunk(IIZ)`, `RF.write` e
`AnvilSaveHandler.flush`: só código do fork e do Forge, nenhum código de mod; nenhuma linha `hoshiestar` em
`CraftWorld.java`; `GanchosParalelo.cargaChunk` (`GanchosParalelo.java:641`) e o caminho até `Barreira.portao`
(`FaseParalela.java:695`); o limite "o portão só segura a entrada" (`Barreira.java:809-810`); `Regionizador.java:18-36`,
`orcamento/Nucleo.java:58,653`, `paralelo/Classificador.java:28,101`, `observador/Foto.java:26`, `Regioes.java:38`;
`wc -l` das ferramentas (10.703 Python, 11.269 sem `.java`); controle positivo do dump: no mesmo `javap`,
`originalLoadChunk` tem o `ChunkGenerationEvent.fire` da DragonAPI no offset 165 e o `wrapOperation` do Hodgepodge em
`populateChunk` no 495 (o dump é depois dos mixins; os offsets do R14 da §5 conferem); `GanchosAdiados.java:356-359`,
`ParaleloJogo.java:195-198`, `docs/10` §4.2 (m-B); custo de `getThreadInfo` com e sem sincronizadores (`CustoMX`); assinaturas `ThreadMXBean.getThreadInfo(long[], boolean,
boolean)`, `ThreadInfo.getLockedMonitors`, `getLockedSynchronizers`, `getLockOwnerId` (`javap` no JDK 8 e no 21); os
modelos da §23 (JDK 21, com JIT e com `-Xint`).

**Não verificado:**
- **Nenhum efeito no servidor:** duplicação por pedido aninhado, publicação por cima, perda por gravação que falha,
  estrago de disco por gravação por cima interrompida, deadlock das exceções (a), (b), (c) e da thread de fora.
- Se algum mod ou plugin do modpack dispara as exceções (a) ou (b), chama `regenerateChunk`, `loadChunk(x,z,false)` ou
  `originalLoadChunk` direto (passo 1).
- Se a Bellow (`loadEntities`) ou o NeoStates (`ChunkDataEvent.Load`) leem o mundo dentro da etapa 2 (gatilho do R6).
- Se a opção (a) do aninhado põe entidade em dobro na lista do mundo (dedução da §3.4; teste do passo 7).
- Se DragonAPI ou CoFH apanham exceção na população (E2); se dá para medir por `IWorldGenerator` sem quebrar o
  `interceptIWG`.
- Se a corrida principal × File IO Thread na mesma coordenada acontece de fato (coberta pelo §6.2 item 4).
- Como a quarentena sabe "o chunk estava no disco" sem ler por fora do Hodgepodge (R9).
- Os pontos exatos de dreno no tick e o valor do prazo (`porta.prazo_ms`).
- Passo 0: boot com classe 65 com ou sem exclusão; o que os transformadores do RFB fazem com classe excluída
  (`LCL_NO_TRANSFORMS`); se a exclusão em `CrucibleCoremodHook` roda antes de qualquer classe do pacote novo carregar;
  versões e ASM do SpecialSource `net.md-5` 1.11.5/1.11.6, Jabel e JvmDowngrader (só busca na web, no pré-desenho);
  o ramo "não dá" (ii) dentro do jar.
- O número da dimensão de cada mundo (survival, SkyBlock, SMP) na produção.
- Valores de `config/` (Hodgepodge, Bellow, NeoStates; lista do `docs/12` §8.2) e se a retrogeração da DragonAPI tem
  lista não vazia.
- Se existe ferramenta que conte entidade por tipo e UUID repetido (não encontrei; o passo 2 faz).
- O tamanho de cada passo do Degrau B (base da estimativa da §20).
- Todo custo (porta, dreno, medição, consulta ao `ThreadMXBean`): só estimado; medido nos passos 5, 6 e 11.
- Pontos que o `revisor` deixou sem conferir nesta rodada: as afirmações [V-pré] sobre os bytes finais (offsets do
  `originalLoadChunk`, mixins do Hodgepodge; a ausência de código de mod em `CPS.loadChunk`, `callStage2` e
  `CW.loadChunk(IIZ)` agora está [V] no dump `srv52`, falta o jar final), o corpo dos mixins `LoadDuringSave`, o texto da
  issue #11 e as decisões 44 a 49.
- O efeito de "suspensa" com raio diferente de 3 na G2 do Degrau B (passo 3).
- Se as threads do agendador do Bukkit são `ThreadPoolExecutor` (a regra A10 ignora o `Worker`; visto só no modelo).
- Se o ponto de troca depois de CPS:199 cobre todos os chamadores reais de `syncChunkLoad` (passo 1 (c)).
- Onde a versão da gravação anda junto do NBT sem mudar o `PendingChunk` (passo 1 (k), passo 8).
- As regras corrigidas das §3.3, §3.4 e §6.2 só foram testadas em modelo (§23), não no código real nem no servidor.
- Do achado 24 (Fable): os bytes finais do Hodgepodge (`LoadDuringSave`, `SaveQueue`, `FastChunkWrite`) não foram lidos
  nesta rodada, só a fonte; se algum plugin ou mod do modpack dispara de fato os gatilhos dos achados 2 a 4 (exceção
  apanhada no meio da carga, thread de fora com trava, tick longo com pedido de fora).
- O custo da consulta da A10 num servidor com muitas threads (ponto seguro da JVM); o modelo mediu uma JVM pequena.
- O trecho de `FaseParalela.guarda` entre a entrada e o portão, para thread de fora (§3.3).

## 23. Revisão do plano

**Status: aprovado.** Primeira rodada: 24 achados, corrigidos. Reconferência (Fable, alto): aprovado com 6 ressalvas menores, corrigidas pelo coordenador no texto (ver o fim desta seção). Revisaram a primeira versão o `revisor` (Opus
`claude-opus-5-5`, esforço alto; lente: perda ou duplicação de bloco, item e entidade; mods e bytecode) e o
`revisor-concorrencia` (Fable `claude-fable-5-2`, esforço alto; lente: thread, trava, espera, parada). Veredito do Fable:
reprovado, com 5 achados importantes corrigíveis no texto. Resultado: **24 achados (15 do `revisor`, 9 do
`revisor-concorrencia`), todos procedem**; 5 deles repetem outro com outra lente (16 = 3, 18 = 5, 19 ≈ 2, 21 ⊃ 7,
23 ≈ 6), e o 24 é a lista do que o Fable confirmou e do que ficou sem verificar. Cada um foi conferido de novo no fonte do fork (`/srv/hoshie/work/Crucible`, árvore `cauldron`),
no dump `srv52` ou por comando antes de mudar o plano. Nenhum foi recusado. As seções citadas são as desta versão.

**Modelos.** As regras corrigidas foram escritas em modelos pequenos, a partir dos modelos dos revisores, em
`/tmp/claude-0/s/481631255640/scratchpad/plano-c-corr/` (fora do repositório, descartáveis). Rodados no JDK 21 com JIT e
com `-Xint`, mesmo resultado:

| Modelo | Base | Resultado | Prova de que enxerga o defeito |
|---|---|---|---|
| `HFalhou2.java` | `HFalhou` do Fable | cenários A, B, B depois da tentativa final, C, D (corrida sem falha) e E (v1 e v2 falham): carga e disco com a versão nova; "RESULTADO: passou" | sem a conferência do item 3 da §6.2: 3 linhas FALHOU; sem a conferência do item 4: 2 linhas FALHOU |
| `HOrfa2.java` | `HOrfa` do Fable | órfã de exceção engolida: 0 aninhados falsos, mesmo objeto, registro vazio; as 4 continuações normais: 0 aninhados falsos; aninhado verdadeiro na etapa 2 devolve o objeto que é publicado; na geração, `Error` e nada publicado; "RESULTADO: passou" | sem o `finally`: 3 cenários FALHOU; entrada nascendo "carregando" no invólucro: o caminho normal vira aninhado e o modelo cai com o erro (o defeito do achado 2) |
| `HPrazo2.java` | `HPrazo` do Fable | thread com monitor: não trava, 1 carga; com `ReentrantLock`: **trava** (resíduo esperado da A10 só com monitores, risco 15); tick longo: 1 carga; prazo com a fase aberta: 0 cargas de fora na fase; principal em `Future.get`: termina, parada de 405-406 ms com prazo de 400 ms; "RESULTADO: passou" | sem a volta pela guarda: carga de fora na fase; sem a regra A10: trava com monitor; desistir depois do começo: 2 cargas |
| `CustoMX.java` | novo | `getThreadInfo` da própria thread: só monitores ~56-72 µs com o heap vazio e com 3,2 GB; com sincronizadores 359 µs vazio e **1,5 s com 3,2 GB** (percorre o heap) | — |

Achados dos próprios modelos: (1) com sincronizadores, a consulta para tudo por segundos num heap grande: a A10 só olha
monitores; (2) toda thread de `ThreadPoolExecutor` segura o sincronizador do `Worker` enquanto roda uma tarefa (visto com
`getLockedSynchronizers`), o que tiraria da porta todo pedido de pool se a regra olhasse sincronizadores.

**Achados importantes**

| # | Achado (de quem) | Conferido em | O que mudou |
|---|---|---|---|
| 1 | `callStage2` é `void`: "devolve o publicado e descarta o seu" não existe; na carga síncrona quem pediu recebe o objeto descartado e o que escrever nele some (revisor) | CIP:36 `void`; AE:166 e AE:338-346 devolvem o objeto da etapa 1; CPS:199 guarda e CPS:214 devolve; único chamador de `syncChunkLoad` é CPS:199 (grep); `callStage3` só roda o `Runnable` (CIP:79-80) | §3.5 (descarte em duas partes: `callStage2` não publica; ponto de troca em `CPS.loadChunk` logo depois de CPS:199); §2.2; §5 linha 2; passo 1 (c); teste do passo 7 confere que o objeto devolvido é o do mapa |
| 2 | Caminhos normais vistos como aninhados (derruba o servidor na geração); §2.2 × §4 se contradiziam; pilha por thread não limpa sem `try/finally` (revisor) | CPS:199, CPS:202-204, CIP:37-40, CPS:192-195; modelo `HOrfa2` (mutação "carregando no invólucro" cai) | §3.4: entrada "pedido" no invólucro de forma livre com `try/finally`, "carregando" só no começo do corpo, ramo `null` não marca, pedido assíncrono não registra, entrada "sem finally" só conta; §2.2 e §4 alinhados; §5 lista os métodos de forma livre (bytes finais `srv52` [V]) |
| 3 | Gravação: versão nova entra enquanto a velha grava; a velha falha depois e o chunk volta no tempo (revisor; o mesmo que o 16) | ACL:229-251, ACL:253-282, RF:186-270; modelos `HFalhou` (falha) e `HFalhou2` (passa) | §6.2 reescrita com o invariante: versão por coordenada (item 2), "falhou" só da mais nova enfileirada (item 3), velha nunca por cima de nova dentro do monitor do `RegionFile` (item 4), leitura no mesmo bloco (item 5); testes do passo 8 e §14 teste 3 com as duas ordens |
| 4 | Opção (b) na etapa 2: o erro nasce em `readFromNBT` e o `catch (Exception)` do Forge anula a entidade ou o tile em silêncio (revisor) | `EntityList.java:171-181`, `TileEntity.java:130-140`; `SimplePluginManager.java:523` (`Throwable`); `EventBus.java:169-173` relança | §3.4: erro é `Error`; marca na entrada conferida no "vai publicar", que lança de novo antes de publicar; tabela A1; passo 1 (j) alargado a todo `catch` que engole; passo 5 refaz com as pilhas reais; risco 17 |
| 5 | Prazo e bandeira de parada soltam a thread de fora com a fase do B rodando (revisor; o mesmo que o 18) | `Barreira.java:809-810` (só a entrada); CPS:176/311; nenhuma guarda do B em `CraftWorld.java`; `GanchosParalelo.java:641`; modelo `HPrazo2` cenário 3 | §3.3: toda volta ao "carrega ela mesma" (prazo, bandeira, rebaixamento, A10) passa de novo pela guarda do B; em CW, por `GanchosAdiados.naoDescarregar` (a mesma de CPS:176; com a fase fechada é ela que anota a escrita de fora; `GanchosParalelo.cargaChunk` não anota e traria de volta a violação falsa do m-B, reconferência); §3.2; §9; §16 item 5; teste do passo 6 e §14 teste 5 |
| 6 | Raio por mundo deixava de fora `Nucleo.java:653` (suspensão que alimenta a G2) e o observador; o `Regionizador` tem um raio só (revisor; o mesmo que o 22) | `orcamento/Nucleo.java:641-656`, `Regionizador.java:18-36`, `paralelo/Classificador.java:28,101`, `observador/Foto.java:26`, `Regioes.java:38`; grep de `RAIO` em `paralelo/` vazio | §8: raio por índice de dimensão dentro do `Regionizador`; `Nucleo.java:653` usa o raio do mundo; observador fica com 3 (dito); efeito na G2 [NV] testado no passo 3; teste 5 da §14 com raio 1 e 4 |
| 7 | Sinal de falha não cobria o `catch` de `writeNextIO` (ACL:275) e era lido num ponto que a exceção pula (revisor) | ACL:271-278, ACL:284-289 | §6.1; §6.2 item 1: o `catch` de ACL:275 também sinaliza; sinal zerado antes e lido depois do `try/catch`; teste no passo 8 |
| 8 | Passo 9 (quarentena, ponto 4 do aviso) sem `revisor-concorrencia`, embora a marca passe de uma thread para outra (revisor) | texto do aviso e do passo 9 | passo 9: a marca entre threads é escrita pelo Opus (escada) e revisada pelo Fable; o resto pelo Sonnet; §7; §15 |
| 9 | Passo 0 não testava o caminho (a) da decisão 57 (reobf moderno), sem declarar o desvio (revisor) | §12 antiga, critérios 1 a 5 | §12.1, §12.2 (classe 65 que cita o Minecraft, remapeada pelo SpecialSource), item 6 da §12.3, três vereditos ("dá", "dá só (b)", "não dá"), §12.4, §12.5 (desvio declarado: ganchos e código antigo ficam em 52); passo 0 na §13 |
| 16 | = achado 3, com modelo: "carga lê v1, disco v2" e a tentativa final gravando v1 por cima de v2; a guarda "só se não há pendente" também falha com dois gravadores (Fable) | `HFalhou`: B e C FALHOU (rodado de novo); `HFalhou2`: passa | como o 3; a corrida do antigo item 8 da §6.2 passa a ser coberta pelo item 4 (risco 7) |
| 17 | Prazo com o pedido já em execução na principal: leitura A trava (thread de fora segura trava que um ouvinte quer), leitura B carrega duas vezes (Fable) | `HPrazo` cenários 1 e 2; CIP:44, CIP:58 | §3.3: posse atômica do pedido; prazo só antes do começo; depois, espera o fim; proposta **A10** (thread com trava não entrega) para o caso que travaria; resíduo (trava invisível ao `ThreadMXBean`) no risco 15; riscos 2 e 19; A2 atualizada |
| 18 | = achado 5, com modelo (Fable) | `HPrazo` cenário 3 | como o 5 |
| 19 | Entrada órfã: limpeza só no dreno deixa janela com aninhado falso (bloco perdido no `corrigir`); para threads de fora nunca limpa (Fable) | `HOrfa` (FALHOU); CIP:36-48; AE:169-201 | como o 2: limpeza pela própria thread no `finally` do invólucro; o dreno só conta as "sem finally"; §4 |
| 20 | Mapa "falhou" sem regra para a descarga de dimensão, que acontece em jogo normal (Fable) | CPS:570-577; CS:971-1008; `AnvilSaveHandler.java:51-63`; MS:625-630 | §6.2 item 8: o mapa mora no ACL do mundo; tentativa final e arquivo à parte na parada (depois do último `flush`) e na descarga de dimensão (depois de CS:996; com `save = false`, direto ao arquivo); risco 18; testes do passo 8 e §14 |

**Achados menores (todos incorporados)**

| # | Achado (de quem) | O que mudou |
|---|---|---|
| 10 | Prazo de 5 s para a principal a cada pedido quando ela espera a thread de fora; "não é pior que hoje" não era exato (revisor) | §3.3 "Custo para a principal": é pior que hoje; recuo por thread (`porta.recuo_s`); passo 6 mede a parada por pedido; risco 16 |
| 11 | Campos sem uso para issues futuras: "por que está carregado" (#9) e prioridade (revisor) | §17: os dois saem (sem R nem Q que os peça); ficam o tipo de estado completo (Q6) e a janela de escrita do R5, que têm requisito aceito |
| 12 | §1 prometia interruptor próprio para a leitura, mas a §11 a punha em `porta.*` (revisor) | §11: seção `leitura:` com `ligado`, `mundos`, `ao_falhar`; §1, §7 e §10 |
| 13 | Passo 4 "junto com 2 e 3", mas depende do veredito do passo 0 (revisor) | passo 4 começa depois do veredito; calendário refeito: 0, 1, 2 e 3 juntos; §13 e §20 |
| 14 | Contagem das ferramentas não batia (10.465) (revisor) | recontado: 10.703 linhas de Python, 11.269 sem `.java` (`wc -l`); §13 |
| 15 | Itens que o revisor não conferiu ([V-pré] dos bytes finais, mixins `LoadDuringSave`, efeito de "suspensa", issue #11, decisões 44 a 49) (revisor) | §22 "Não verificado"; a forma livre de `CPS.loadChunk`, `callStage2`, `CW.loadChunk(IIZ)`, `RF.write` e `flush` foi conferida agora no dump `srv52` |
| 21 | Gravação: `catch` de ACL:275; sinal zerado; pendentes e "falhou" no mesmo bloco; tentativa final sem segurar `syncLockObject` e antes de fechar os arquivos; `prazo_final_s` por mundo ou total (Fable) | §6.2 itens 1, 5 e 8; §11 (`prazo_final_s` é total) |
| 22 | Porta, texto a fechar: (1) threads das exceções e de depois do prazo também não esperam; (2) custo do prazo para a principal; (3) rebaixar o modo com fila; (4) `regenerateChunk` de thread de fora; (5) gancho "fora" antes do `return` de CPS:576; (6) modo efetivo `volatile` (Fable) | (1) §3.5; (2) como o 10; (3) §3.3 e §10; (4) §3.5; (5) §5 linha 4; (6) §3.3 e §4 |
| 23 | Raio: `Nucleo.java:653` e `Foto.java:26`; raio 1 ou 2 com o paralelo nunca testado (Fable) | como o 6 |
| 24 | O que está certo e o que ficou sem verificar: as 4 ressalvas da 31e acertadas; a regra 2 (parada não presa) fecha; a principal nunca espera outra; a bandeira (c) coerente com MS:566-587 e `RestartCommand.java:27`. Sem verificar: bytes finais do Hodgepodge (o Fable leu a fonte), efeito no servidor, se plugin ou mod do modpack dispara os gatilhos dos achados 2 a 4, valores de `config/` (Fable) | confirmações registradas; os "sem verificar" foram para a §22 |

**O que a reconferência deve atacar** (partes novas de concorrência, sem código, só modelo):
- [ ] §3.3: posse atômica do pedido, prazo só antes do começo, volta pela guarda do B (inclusive pelo caminho de CW),
  recuo, rebaixamento; e a proposta A10 com o `ThreadMXBean` (o que ela não vê, risco 15).
- [ ] §3.4: "pedido" × "carregando", `try/finally` nos invólucros, entrada "sem finally" só contando, janela da etapa 1.
- [ ] §3.5: descarte em `callStage2` mais o ponto de troca depois de CPS:199; o que acontece com o objeto descartado.
- [ ] §6.2: invariante da versão (itens 2 a 6), conferência dentro do monitor do `RegionFile`, tentativa final na parada e
  na descarga de dimensão, orçamento total.
- [ ] §8: raio por dimensão dentro do `Regionizador` e em `Nucleo.java:653`, efeito na G2.

**Reconferência (`revisor-concorrencia` Fable `claude-fable-5-2`, esforço alto): aprovado com ressalvas.** Os 5 achados
importantes do Fable estão corrigidos; rodou os modelos `HFalhou2`, `HOrfa2` e `HPrazo2` com JDK 21, com JIT e com
`-Xint` (passam). Ressalvas menores, todas aplicadas ao texto pelo coordenador, como o Fable as descreveu:

| # | Ressalva | Onde ficou |
|---|---|---|
| R1 | "Em trânsito" estreito apagava a versão gravada e a tentativa final gravava v1 por cima de v2 (modelo `HVersaoLimpa`) | §6.2 item 2; teste do passo 8 cobre essa ordem |
| R2 | Existe saída para o caso do risco 15: a thread de fora que é dona da trava da principal sai com erro (modelo `HSaida`) | §3.3; opção (v) da A10 |
| R3 | Gancho da descarga de dimensão dentro do `try` (pulado por `MinecraftException`); gravações pendentes do ACL; reabertura dos arquivos | §6.2 item 8; passo 8 |
| R4 | `finally` tira só a própria entrada; "pedido" de outro dono é cruzado; caminho de `CW.loadChunk(x,z,false)` sem `callStage2` | §3.4 |
| R5 | Tabela desta seção citava `GanchosParalelo.cargaChunk` no caminho de CW; o certo é `GanchosAdiados.naoDescarregar` (§3.3) | achado 5 acima |
| R6 | Não verificado: bytes finais do Hodgepodge e o sinal por thread; versão gravada quando a instância do `RegionFile` é trocada (`RegionFileCache:57-64, :77-89`; o monitor passa a ser por instância); custo da A10 com muitas threads | §22; passo 1 e passo 8 conferem |

Teste a acrescentar no passo 8: a versão gravada de X sobrevive enquanto X está em "falhou" ou na cópia da tentativa
final, e a troca de instância do `RegionFile` no meio de uma gravação não deixa velha por cima de nova.

### Ajustes do passo 1 (2026-12-06)

Os 15 ajustes do levantamento do passo 1 e a opção 1 da issue #15 (decisão 63, provisória) foram aplicados a este plano,
mais quatro notas curtas (ChunkGate na §5, SaveRelief na §9, ouvinte Bukkit de `ChunkPopulateEvent` na §7 e
`Barreira.java:792` na §17). Relatório: `docs/pesquisa/degrau-c-passo1-levantamento.md` (seção "AJUSTES").
