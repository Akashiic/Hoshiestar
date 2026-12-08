# Porta de carga de chunk e configuração por mundo (`porta`, Degrau C, passo 3)

Plano: `docs/13-plano-degrau-c.md` (seções 8, 10, 11 e 13, passo 3). **Neste passo só existem as chaves, a leitura delas,
as recusas do boot, o raio de junção por mundo e o esqueleto do comando.** Nenhuma porta funciona ainda (os ganchos vêm
nos passos 4 a 9). Tudo desligado = o servidor é o original.

## 1. As chaves do `hoshiestar.yml`

| Chave | Padrão | O que é |
|---|---|---|
| `porta.ligado` | `false` | chave do recurso. `false` = nenhum gancho roda (campo `static final` `Porta.LIGADO`) |
| `porta.modo` | `contar` | `contar`, `principal` ou `corrigir` (padrão dos mundos ligados) |
| `porta.mundos` | vazio | vazio = todos; ou lista de nomes de mundo ou números de dimensão: `survival,smp,7` |
| `porta.modo_por_mundo` | vazio | exceções ao modo: `skyblock:contar,smp:principal` |
| `porta.aviso_espera_ms` | `1000` | fatia da espera de thread de fora no dreno (só avisa) |
| `porta.prazo_ms` | `5000` | pedido na fila depois disso: a thread de fora volta ao caminho de hoje |
| `porta.recuo_s` | `60` | depois de um prazo vencido, os pedidos daquela thread não esperam por esse tempo |
| `porta.trava_nao_entrega` | **`true`** | regra A10 (aceita pelo admin, decisão 59d); só tem efeito com a porta ligada (passo 6) |
| `porta.aninhado_geracao` | `erro` | no `corrigir`: `erro` ou `contar` |
| `porta.aninhado_etapa2` | `devolver` | no `corrigir`: `devolver` ou `erro` |
| `leitura.ligado` | `false` | política de leitura que falha, independente da porta (`Porta.LEITURA_LIGADA`) |
| `leitura.mundos` / `leitura.ao_falhar` | vazio / `quarentena` | mundos; `quarentena`, `parar` ou `original` |
| `gravacao.ligado` | `false` | conserto da gravação que falha (`Porta.GRAVACAO_LIGADA`) |
| `gravacao.mundos`, `gravacao.max_falhou`, `gravacao.prazo_final_s` | vazio, `4096`, `30` | mundos; entradas em "falhou" antes do aviso; orçamento da tentativa final |
| `regioes.raio_por_mundo` | vazio | raio de junção por mundo, mínimo 1: `skyblock:1,smp:4,survival:mundo` |

Valor inválido (texto fora da lista, número fora da faixa): aquela chave usa o padrão e sai um aviso no log (as faixas
dos números são só de sanidade; os valores finais são do passo 6: **não verificado**).

**Listas por mundo** (`ListaPorMundo`): texto separado por vírgula; cada item é um **número de dimensão** (`7`, `-1`) ou um
**nome de mundo** (`survival`, sem diferença entre maiúsculas e minúsculas), com valor opcional depois do último `:`.
O nome é ligado à dimensão quando o mundo carrega (nome do `WorldInfo`; **não verificado em jogo**: o código do Cauldron
põe o nome da pasta do mundo, `World.java:411,553`). Nome que casa com várias dimensões vale para todas; número vence nome
na mesma dimensão. Nome que não existe: **só aviso** (no log, uma vez, 1200 ticks depois do início, e em `hoshie porta estado`).
Item repetido: vale o último, com aviso.

## 2. Raio de junção por mundo (`regioes.raio_por_mundo`)

- Valor inteiro **≥ 1** = quantas seções de 16×16 chunks (Chebyshev) ainda juntam duas seções do mundo. Padrão 3 (`Regionizador.RAIO_JUNCAO`).
- `mundo` = o mundo inteiro é **uma região só**: a dimensão entra na **mesma lista** de `orcamento.sempre_junto_dimensoes`
  (dentro de `Regionizador.calcular`; não há segunda lógica).
- Valor **menor que 1**, vazio ou que não é número nem `mundo`: **recusa com motivo** (log e `hoshie porta estado`); o raio daquele
  mundo fica em 3. Raio 0 quebraria a premissa "a borda de uma região nunca encosta em chunk ativo de outra".
- Não há teto no plano (custo de uma seção: (2r+1)² consultas): **não verificado**. Raio 1 ou 2 com o paralelo ligado nunca foi testado em jogo (teste 5 da §14).
- Onde vale: o **interior do `Regionizador`** (raio por índice de dimensão, guardado no `Mapa` que ele devolve) e a suspensão por
  seção desconhecida do orçamento (`Nucleo.desconhecida`), que usa o raio **do mundo da seção** e o do mapa em uso. Num mundo
  inteiro, a seção desconhecida suspende **todas** as regiões do mundo (ela se juntaria de qualquer distância; vale também para
  `orcamento.sempre_junto_dimensoes`, o que é mais conservador que antes).
- O **observador** (`observador/Foto`, `Regioes`) fica com 3 (medição).
- **Threads:** os itens do yml são imutáveis; a tabela dimensão → raio só cresce quando um mundo com nome carrega, é montada na thread do
  servidor (`Regionizador.calcular`) e publicada por `volatile` como tabela imutável. O mapa que o Degrau B lê é imutável e traz o seu raio.

## 3. Recusas do boot

Motivo no log e em `hoshie porta estado`; o mundo afetado fica em `contar`:

1. modo `principal`/`corrigir` (padrão ou por mundo) **sem veredito do passo 1**: hoje a lista de vereditos (`Revisados.VEREDITOS`) é vazia = recusa;
2. jar de terceiros com SHA-256 diferente do revisado (`Revisados.TERCEIROS`: mecanismo pronto, lista vazia; o passo 5 a preenche e traz a busca do SHA-256 dos jars);
3. `regioes.raio_por_mundo` com valor menor que 1 (o raio daquele mundo fica em 3);
4. nome de mundo que não existe: **só aviso**.

## 4. Comando `hoshie porta`

`estado` (padrão): chaves efetivas, modo efetivo por mundo com o motivo, raio por mundo, recusas, nomes sem mundo.
`pilhas [n]` e `quem <x> <z>` (passo 5): amostras de pilha e quem pede ou carrega o chunk (sem porta ativa: "sem porta ativa"); `modo`: passo 6; `injetar`: ferramentas de teste do passo 2 (seção 7; só com `-Dhoshiestar.porta.teste=true`, senão responde "nao existe").

## 5. Testes

`src/test/porta/teste-porta.bash` (roda no `servidor/test.sh`): leitor das listas; chaves no yml (padrões, arquivo válido,
inválido); cada recusa com listas revisadas injetadas; raio 1, 3, 4 e `mundo` no mapa, dos dois lados de cada limite; dois mundos com
raios diferentes no mesmo cálculo; suspensão no raio do mundo; guarda G2 do `Classificador` real do Degrau B vendo a suspensão;
bytecode `static final` dos três interruptores e classes sem Minecraft. Passo 2 (`TesteInjecaoPorta`, rodado duas vezes na JVM 21,
com e sem `-Dhoshiestar.porta.teste=true`): regras de gravação (por mundo e chunk, uma vez e sempre, `IOException` e
`RuntimeException`, lenta e depois falha, mundo inteiro), alvos armados (consumidos uma vez sob disputa de 8 threads), o
comando que só anota, e a coreografia das threads com uma "carga" falsa que nunca volta (a principal sai no prazo do `tryLock` e
do `Future.get`; o vigia interrompe a thread de fora). Desligado: tudo recusado e o gancho de gravação nem conta.

Passo 5 (rodada 2), no mesmo script: `TesteGanchosPorta` (modos `normal`, `sem21` e `desligado`: com `porta.ligado: false` nenhum gancho
cria mundo, conta erro ou carrega a fachada, mesmo sem a guarda de quem chama); `TesteFachadaPorta` (fachada e núcleo reais, modo
`principal`: tradução do bilhete com `releia` e `ENTREGUE`, erro do jogo chegando a quem pediu, identidade de thread, descarga de
mundo, corrida de criação); `TesteInvolucroJogo` e `TesteEtapa2Real` (CPS, CW e `callStage2` reais do build: entrada, releitura I14,
`finally`, ordem dos ganchos); `TesteBytecodeGanchos` (forma R14 inteira: `astore*`, retornos, `athrow`, tabela de exceções e locals
de `originalLoadChunk`, `safeLoadChunk`, `unloadQueuedChunks` e `ACL.loadChunk`; nenhuma referência nossa além de `Porta.LIGADO`,
`Porta.naoLiga()` e `GanchosPorta` void; cada chamada de gancho com a sua guarda). Mutações a mão: 10 de bytecode (`MutaBytecode`),
2 do I14 (`mutacao-i14.bash`) e 11 da fachada, da identidade, do Unload, do desligado e do `callStage2` (`mutacao-fachada.bash`).

## 6. Não verificado

Passo 5: forma final do bytecode de CPS e ACL no jar (binpatch sobre o vanilla ofuscado) com DragonAPI e Hodgepodge aplicados; fachada
no classloader real; `hoshie porta quem 0 0` em servidor; registro do ouvinte de `WorldEvent.Unload` no `EVENT_BUS` fora da carga de
mods (o Forge pode logar um ERROR "Unable to determine registrant mod"; registrar no boot é do passo 6); `JogoPortaMc.guardaB` e
`carregarNaPrincipal` (a carga de um `CW.loadChunk(x, z, false)` entregue ao dreno viraria geração: tratar no passo 6).
`chunkExists` roda duas vezes por pedido assíncrono (uma na guarda do involucro, outra no original). Os ramos de descarga recusados
(evento cancelado, chunk mantido por atividade) não registram o motivo (plano §5, caminho 4): fica para o passo 6 ou 7.

Nome do mundo em jogo (produção); momento do aviso de nome inexistente com mundos que carregam tarde; faixas finais dos números; teto do raio; raio 1 e 2 com o paralelo ligado.
Precisa de revisão do `revisor-concorrencia` (mapa que o Degrau B lê e suspensão que alimenta a G2).

## 7. Ferramentas de teste: `hoshie porta injetar <tipo>` (passo 2)

**Só com `-Dhoshiestar.porta.teste=true`** (campo `InjecaoPorta.TESTE`, `static final`, lido uma vez; sem ele nenhum ouvinte nasce,
nenhuma thread nasce e o gancho do servidor é dobrado pelo JIT). Nunca use em produção; só em cópia de teste. Estilo do
`hoshiestar.paralelo.Injecao`: o comando só **anota**; quem executa é a thread certa (File IO Thread no gancho de gravação, a
thread que roda o evento nos alvos armados, a principal no começo do tick nos pedidos). O resultado vai para o log
(`[porta-teste] (thread X) ...`) e para `hoshie porta estado` (contadores, alvos armados, última coreografia de thread, 40 últimas
ocorrências). Nada aqui conserta nada: cada tipo mostra o **defeito de hoje**, para provar que o teste o enxerga.

**Única linha em classe do servidor:** `RegionFile.write`, primeira linha dentro do `try`:
`if (hoshiestar.porta.InjecaoPorta.TESTE) hoshiestar.porta.InjecaoGravacao.aoGravar(this.fileName, x, z); // Hoshiestar`
(uma chamada `static`, sem `try/finally` nem `return` novos; longe das âncoras da DragonAPI, que estão em `CPS.unloadQueuedChunks`,
`CPS.populate` e `GameRegistry.generateWorld`). Sem patch não dá para fazer uma `IOException` nascer **abaixo** do `catch` do
`RegionFile`. Todo o resto usa só `hoshiestar.*` e eventos do Forge. Coordenadas = chunk (`<cx> <cz>`, `* *` = todos); opções
`mundo=N` (padrão 0). O mundo de cada arquivo `r.X.Z.mca` vem de um registro "pasta -> dimensão" que o jogo preenche com `AnvilChunkLoader.chunkSaveLocation` de cada mundo carregado (a cada 20 ticks e em `WorldEvent.Load`), então vale também para mundo de mod com pasta de outro nome; pasta não registrada não casa com regra nenhuma e só aumenta `gravacao.pasta_desconhecida`, `vezes=N|sempre` (padrão 1).

| Comando | Como provoca | Efeito de hoje (porta desligada) |
|---|---|---|
| `gravar io <cx> <cz>` | `IOException` dentro do `try` de `RegionFile.write` | só `printStackTrace` no `RegionFile`; o dado dessa versão **não chega ao disco** e ninguém é avisado; contador `gravacao.falha_io` |
| `gravar runtime <cx> <cz>` | `IllegalStateException` no mesmo ponto | atravessa o `RegionFile`; cai no `catch (Exception)` de `ACL.writeNextIO` (ACL:275); `gravacao.falha_runtime` |
| `nbt <cx> <cz> [vezes=]` | ouvinte de `ChunkDataEvent.Save` põe um texto de 70000 caracteres no NBT; o `writeUTF` lança `UTFDataFormatException`. **Padrão `vezes=sempre`**: com `vezes=1` o evento dispara uma vez, mas a fila de gravação guarda uma entrada por chunk e um salvamento seguinte do mesmo chunk (sem veneno) pode **trocar** a entrada antes de a File IO Thread gravá-la; aí nada falha (visto no teste da rodada 1: só `vezes=sempre` falhou). O log conta os salvamentos que o alvo viu (`nbt.saves_vistos`) e diz quais passaram sem veneno. Qual dos salvamentos trocou a entrada no ACL com o mixin do Hodgepodge: **não verificado** | cai em ACL:275; a versão se perde; `disparou.nbt` |
| `lenta <cx> <cz> ms=N [depois=io\|runtime\|nada]` | a gravação dorme N ms (versão 1 **em voo**), depois falha ou grava | só a File IO Thread grava, em ordem: uma versão 2 espera na fila pendente (sem corrida); **segura o monitor do `RegionFile`**: leitura do mesmo arquivo pela principal espera. Teto 20 s por gravação e 60 s de sono total **somado entre todas as regras** (ms x vezes que ainda restam; uma regra nova que passa de 60 s com as anotadas é recusada; `injetar limpar` zera); `vezes=sempre` com sono é recusado (o `stop` ficaria preso). `gravacao.lenta` |
| `aninhado etapa2 <cx> <cz>` | `ChunkDataEvent.Load` (dentro de `CIP.callStage2`) pede o mesmo chunk de novo. Precisa de chunk no disco e descarregado; a principal faz o pedido que dispara (`disparar=nao` desliga) | a segunda carga corre por dentro da primeira, sem erro; veja `publicacao #2`. **O aviso "already being loaded" não sai aqui**: ele só existe em `CPS.originalLoadChunk` (geração, `loadingChunks.add` falha); chunk que está no disco vai por `ChunkIOExecutor.syncChunkLoad` e não passa por lá (visto no teste: a geração de (60,60) deu o aviso, a etapa 2 não) |
| `aninhado geracao <cx> <cz>` | `ChunkProviderEvent.ReplaceBiomeBlocks` (terreno, antes de publicar). Chunk novo | idem; duas gerações, dois objetos |
| `aninhado populacao <cx> <cz>` | `PopulateChunkEvent.Pre`; a principal carrega o bloco 2x2 para a população correr | o chunk já está no mapa: a segunda carga devolve o mesmo objeto |
| `duplo <cx> <cz>` | `CPS.loadChunk(x,z,Runnable)` (fila assíncrona) e, no mesmo tick, `CraftWorld.loadChunk(x,z,false)`. Precisa de chunk no disco e descarregado; senão "NAO APLICAVEL" | dois `ChunkEvent.Load` do mesmo chunk, objetos diferentes (`publicacao #2 ... PUBLICADO DE NOVO`) |
| `regenerar <cx> <cz>` | `CraftWorld.regenerateChunk` (**apaga** o chunk de teste) | velho descarregado sem salvar, novo publicado por cima |
| `thread sem_trava <cx> <cz>` | thread daemon pede `CPS.loadChunk(x,z)` | esperado: carrega sozinha, sem esperar ninguém (o fonte de `CPS`, `World` e `Chunk` não tem trava de thread: `grep AsyncCatcher` vazio); se a carga lançar, vira `thread.carga_falhou`. **Nenhum tipo de thread foi visto em jogo** |
| `thread monitor <cx> <cz> [ms=3000]` | a thread de fora faz `synchronized(M)` e pede a carga; a principal, no próximo tick, quer `M` | a de fora carrega; a principal espera ela soltar (`thread.principal_esperou_monitor`) |
| `thread monitor_pm ...` | o mesmo com `M` = o `SimplePluginManager` (exceção **(b)**, simulada; o `callEvent` real da principal também o quer) | idem |
| `thread trava ... [ms= limite=5000]` | `ReentrantLock` na de fora; a principal usa `tryLock(limite)` | a principal pega ou estoura o prazo (`thread.principal_estourou_trava`) |
| `thread future ... [ms=1000 limite=5000]` | a principal fica presa em `Future.get(limite)` esperando a thread de fora, que carrega e trabalha `ms` | a principal para por até `limite` (`thread.future_voltou` ou `future_estourou`; no estouro `cancel(true)`) |
| `thread laco <cx> <cz> [n=20 ms=200]` | a thread de fora pede `n` cargas seguidas em chunks vizinhos | **só o gatilho** do "prazo vencendo com a fase do B rodando" (use com `paralelo.modo: paralelo`); o efeito só faz sentido com a porta |
| `excecao es <cx> <cz>` | thread chamada `Chunk I/O Executor Thread-teste-N` (o prefixo que o B reconhece) pede a carga: exceção **(a)**, **simulada** | carrega sozinha. A thread real do pool só roda `callStage1`; usá-la exigiria patch em `CIP` (não feito) |
| `excecao parada <cx> <cz>` | alvo armado: no primeiro `WorldEvent.Save` com o servidor já parando: o laço já saiu (`!isServerRunning()`: `stop`, ou o gancho da parada) **ou** a thread é a `ServerShutdownThread` (SIGTERM com a parada do Hoshiestar desligada: `stopServer` roda lá sem `initiateShutdown`) a thread da parada pede a carga: exceção **(c)** | a thread da parada carrega sozinha; o nome da thread vai no log |
| `dimensao <N>` | regra "toda gravação do mundo N falha com `IOException`, sempre"; a principal marca os chunks carregados como modificados e chama `DimensionManager.unloadWorld(N)` (recusa: mundo 0, jogador no mundo, `keepLoaded`; na recusa, ou se o mundo ainda estiver carregado 200 ticks depois do pedido (evento cancelado por plugin, mundo fora do console), a regra "sempre" do mundo é tirada e o log diz; contador `dimensao.N.nao_descarregou`). **Precisa de chunk carregado no mundo**: com 0 chunks nada cai na regra e o log diz "NAO PROVA NADA" (`dimensao.N.sem_chunk`); use `marcar ... abrir=sim` antes (roteiro em 7.1). **A regra do mundo inteiro sai sozinha em `WorldEvent.Unload`** (depois do salvamento do descarregamento; **não** na parada do servidor: nem quando o laço já saiu, nem na `ServerShutdownThread` do SIGTERM, onde `isServerRunning()` ainda é verdadeiro); regra de um chunk só não é tocada | o mundo descarrega; as gravações falham e só há `printStackTrace`; nenhum aviso sobre dado perdido (`WorldEvent.Unload` registra os contadores). Visto na rodada 1: mundos 7 e 62 descarregam de verdade (`Unloading dimension 7`), só não havia chunk carregado |
| `erro terreno\|populacao <cx> <cz> [disparar=sim]` | `RuntimeException` em `ReplaceBiomeBlocks` / `PopulateChunkEvent.Pre` | terreno: `CPS.originalLoadChunk` embrulha em `ReportedException` ("Exception generating new chunk") e sobe: **o servidor de teste cai** (crash report); população: sobe por `CPS.populate` e, com `disparar=sim`, **o ouvinte do tick relança e o servidor de teste também cai** (visto na rodada 1) |
| `salvar [mundo=N]` | a principal chama `WorldServer.saveChunkData()` no próximo tick (esvazia a fila de gravação pendente **na principal**, como faria um plugin: o "segundo gravador"). Uso: `lenta <cx> <cz> ms=N` (v1 em voo, segurando o monitor), salvar o chunk de novo (v2 pendente) e `salvar` | a principal tira a v2 da fila e tenta gravar; **espera o monitor do `RegionFile`** até a v1 acabar (até N ms). Hoje o levantamento (h) não achou segundo gravador no fork; este comando o cria à mão. `salvar.pedido`, `salvar.feito` |
| `marcar <cx> <cz> <valor> [mundo=N] [abrir=sim]` | a principal carrega o chunk (gera, se não existir), põe um baú em `x=cx*16+8, y=250, z=cz*16+8` com um papel no slot 0 chamado `hoshie-marca-<cx>-<cz>-<valor>` e marca o chunk como modificado. `valor` = 1 a 24 de `[a-z0-9_]` (as opções passam por minúsculas). Se o baú já existe, só troca o papel (v1 vira v2). `abrir=sim`: se o mundo (não 0) está descarregado, `DimensionManager.initDimension(N)` o abre antes (recusa se o hotload não abrir). Substitui o `summon` do console, que falhava porque o `save-all` põe na fila de descarga todo chunk sem jogador | é o jeito **confiável** de pôr dado novo no chunk. Offline: `tools/mundo_entidades.py` conta o papel como `marcador <mundo> hoshie-marca-... 1` (um valor por versão) |
| `descarregar <cx> <cz> [mundo=N]` | a principal chama `CPS.unloadChunksIfNotNearSpawn(cx, cz)` e diz se o chunk entrou em `chunksToUnload` (só entra fora da área do spawn: 128 blocos do ponto de spawn, no mundo que mantém o spawn; o mundo sem `keepLoaded` aceita qualquer chunk). **É só um pedido: o chunk pode não descer** (jogador no mundo ou perto, `ChunkUnloadEvent` cancelado por plugin, ticket/`keepLoaded` que o segure); se descer, é no tick do mundo e **é salvo ao descer** | o salvamento do descarregamento cai na regra de gravação, se houver |
| `ler <cx> <cz> [mundo=N] [abrir=sim]` | a principal diz se o chunk estava carregado (o dado vem da **memória**: não prova nada sobre o disco) ou só no disco, e qual marca ele tem (`NENHUMA` se não há baú ou o papel tem outro nome). Não gera terreno (chunk fora da memória e do disco: `NENHUMA`) e não marca o chunk. Se o chunk vem do disco, o dado pode vir da cópia em voo do Hodgepodge (`loadInFlight`) | só lê; contadores `ler.valor.<v>`, `ler.sem_marca`, `ler.sem_dado` |
| `limpar` | tira regras, alvos, cenário e fila (contadores ficam) | |

### 7.1 Roteiros com `marcar`, `descarregar`, `ler` (rodada 2; ainda **não rodados** num servidor)

**"Volta o dado velho" (porta desligada).** Escolha um chunk fora da área do spawn que **nunca** tenha sido tocado por `aninhado`, `duplo` ou `regenerar` (esses deixam objeto duplicado em `loadedChunks`).
1. `injetar marcar <cx> <cz> v1`; `save-all`; espere uns 5 s. Confira v1 no disco (offline, em cópia, ou pela hora do `.mca`).
2. `injetar gravar io <cx> <cz> vezes=sempre` (sempre: uma regravação no meio não escapa).
3. `injetar marcar <cx> <cz> v2`; `injetar descarregar <cx> <cz>`; espere no log `IOException injetada ... (<cx>, <cz>)`.
4. **Só depois da falha:** `injetar ler <cx> <cz>`. Esperado hoje: `marca = v1` (o velho). Antes da falha a cópia em voo do Hodgepodge pode devolver v2.
5. Deixe a regra ligada até o `stop`. Offline: `marcador ...-v1` 1 e `-v2` 0.
Variante lenta (v2 entra com v1 em voo): `marcar v1`; `lenta <cx> <cz> ms=8000 depois=io`; `save-all`; dentro dos 8 s `marcar v2` e `descarregar`; `ler` depois da falha e da gravação de v2: esperado hoje v2 (v1 falhou, v2 gravou). Sem o v2: `lenta ... depois=io` + `descarregar` + `ler` volta o que estava no disco.

**Dimensão descarregando com a gravação falhando** (mundo sem `keepLoaded`, ex.: 7 ou 62; o tipo de cada número é **não verificado**).
1. `injetar marcar <cx> <cz> v1 mundo=7 abrir=sim`; `save-all` (v1 vai ao disco; o `save-all` põe o chunk na fila e a dimensão, vazia, pode descarregar sozinha: **espere a linha "Unloading dimension 7" no log**).
2. **Só depois dessa linha**, arme `injetar gravar io * * mundo=7 vezes=sempre`. O `WorldEvent.Unload` tira todas as regras `* *` do mundo: armada antes, ela sai junto com o descarregamento do passo 1 e o passo 3 grava sem falha. (Se a dimensão não descarregar sozinha, não há o que esperar: arme já.)
3. `injetar marcar <cx> <cz> v2 mundo=7 abrir=sim` (abre a dimensão de novo, lê v1 do disco e troca para v2). **Sem `save-all` entre os passos 3 e 4.** A coleta de lixo de chunks (a cada 600 ticks do mundo) pode esvaziar e descarregar a dimensão sozinha entre os passos: rode 1 a 4 em menos de 30 s.
4. `injetar dimensao 7` (força) **ou** `injetar descarregar <cx> <cz> mundo=7` (o último chunk saindo descarrega o mundo).
5. Espere `IOException injetada` e `o mundo 7 descarregou` + `a regra de gravacao do mundo inteiro foi TIRADA`. `injetar ler <cx> <cz> mundo=7 abrir=sim` deve voltar v1; offline, `DIM7/` tem `-v1` e nenhum `-v2`.

### 7.2 Ferramentas offline da rodada 2 (Python)

- `tools/mundo_comparar.py zero <X> <Y> --saida arq`: **todas** as diferenças (sem corte de linhas), entidade casada por UUID (mob que andou = um objeto com campo `/Pos[]` mudado), contagem de **objetos distintos**, rótulo por linha (`relogio-de-parede`, `descarga-em-hora-diferente`, `movimento`, `so-em-um-lado`, `outro`: o rótulo só separa, não prova; `descarga-em-hora-diferente` exige que a diferença do `ticksLived` seja **igual** à do `LastUpdate` do chunk) e, por dimensão, os chunks cujo `LastUpdate` difere entre X e Y, cada um com uma marca: `descarga em hora diferente` (nenhum dos dois é o salvamento da parada do seu lado), `salvo no fim so de um lado` ou `salvo no fim nos dois lados` (o salvamento da parada = o maior `LastUpdate` de cada lado). No A1 x A2 da rodada 1: 3 chunks de "descarga em hora diferente" (82551 x 82789), 11 "salvo no fim só de um lado"; no mundo -1, 17 de 20 chunks diferem (76908 x 77030) sem nenhuma diferença de conteúdo. O modo `mca` antigo (chave por posição) não mudou; `--chave-entidade uuid` o troca.
- `tools/mundo_comparar.py classes <X> <Y> [--saida arq] [--referencia classes-do-jar-antigo]`: agrupa por (dim, tipo, id do bloco/tile/entidade, campo sem índice). Com `--referencia` lista as classes do par que o par de referência não tem (`NOVA`, saída 1) e avisa as que passam do dobro (`AVISO-DOBRO`). **Quem decide o critério A (zero literal, precedente do B ou o critério por classes) é o admin**; a ferramenta serve aos três.
- `servidor/src/test/porta/ferramentas/limpar_vivos.py <mundo> [--manter pref1,pref2] [--simular]`: tira da dimensão as entidades vivas (`HealF`) sem nome de montagem; item no chão, moldura e tiles ficam. Só em cópia parada; recusa as bases.
- `montar_mundo.py ... --y ALTURA`: altura da montagem (padrão 64, logo acima do chão do chunk plano que a ferramenta cria). Em chunk que já existe, escolha uma altura de **ar**: a ferramenta não limpa terreno (uma moldura com bloco dentro da caixa dela cai na checagem dos 100 ticks), e `por_bloco` agora zera o meta e o Add da posição. Montagem em chunk real do base-68 (não plano): **não verificada**.
- `montar_mundo.py ... --molduras N`: molduras (`ItemFrame`) penduradas num bloco de pedra posto pela montagem, com item de nome único: marcada que **não anda**. Que a moldura fique pendurada em jogo: **não verificado**.
- `b_roteiro_paralelo.py base ... --sem-grade --sem-tick-aleatorio`: usa o mundo que já está na cópia (sem montar a grade do B) e aplica `gamerule randomTickSpeed 0`; cada execução guarda `<saida>.console.log`, e `congelado` guarda `<saida>.congelar.txt`.
- **O defeito do "congelado" NÃO foi consertado no comportamento**: a ferramenta agora guarda o `console.log` e o resultado do `congelar` de cada execução e o comparador mostra o `LastUpdate` e a marca de cada chunk, mas o momento em que um chunk fora do spawn sai da memória continua variando entre execuções.
- **O `congelar` para todos os mundos** (patch 0031: o laço de `updateTimeLightAndEntities` pula todos). O que ainda varia entre duas execuções é o **momento em que um chunk fora do spawn sai da memória** (rodada 1: tick 82551 contra 82789; os `ticksLived` diferem 238); quem segura e solta esses chunks **não está provado**. A ferramenta não consegue evitá-lo: ela o **mostra** (`LastUpdate` por chunk) e guarda o `console.log` para ligar a chave de log de descarga do Crucible na rodada seguinte.

**O que não dá hoje (e o que fica "não verificado"):**
- Erro de terreno, aninhado na geração e erro de população só valem em mundo cujo gerador **posta** esses eventos (o `ChunkProviderGenerate` do mundo 0); em outro gerador o alvo fica "armado, nunca disparou" no `estado`. Não apliquei `GameRegistry.registerWorldGenerator` (usa `activeModContainer()` e a DragonAPI troca `generateWorld`).
- Exceção (a) com a thread real do pool de E/S: não dá sem patch; só a simulada pelo nome. Exceção (b): é o `thread monitor_pm` (a thread de fora segurando o monitor do `SimplePluginManager`); a regra de "quem é esta thread" da porta ainda não existe.
- Monitor (`synchronized`) não tem espera com prazo em Java: a espera da principal acaba quando a thread de fora solta; se a carga dela ficar presa numa chamada que não aceita interrupção, a principal fica presa. O vigia interrompe a de fora em `ms + 10 s` (no `laco`, `n x (ms + 2 s) + 10 s`, com teto absoluto de 10 min; se cortar, o `estado` diz "cortado pelo vigia apos k de n"). Esse limite só está provado no teste isolado. **Com `paralelo.modo: paralelo` o vigia NÃO limita `monitor`/`monitor_pm`**: o portão do B engole a interrupção (`Barreira.java:869-873`, `catch (InterruptedException)` só marca `interrompida` e volta a esperar), então a principal fica presa até a thread de fora soltar o monitor (no máximo `ms`). Só o `ms` (teto 20 s) limita ali.
- "Prazo vencendo com a fase do B rodando": só o gatilho (`thread laco`); sem a porta não há prazo para vencer.
- **Nada desta seção foi visto rodando num servidor** (só o build, o bytecode do `RegionFile` compilado e os testes isolados): gravação, eventos, thread de fora, dimensão. O gancho dentro do `binpatches.pack.lzma` do jar também não foi aberto. O Hodgepodge reescreve partes de `ACL`: o efeito exato de `nbt` e `runtime` no jogo é **não verificado**.
- Um cenário de thread por vez (`injetar limpar` solta o atual).
- **Só uma regra age por gravação**: se duas regras casam o mesmo chunk (ex.: `gravar io * *` e `lenta 3 5 ...`), a que foi anotada primeiro consome a gravação e esconde a outra (o `aoGravar` para na primeira que casa e ainda tem `vezes`). Para combinar, use a `lenta ... depois=io` numa regra só, ou espere a primeira acabar.
- O teto de sono (60 s) conta o sono pendente das regras **e o já em voo** (gravação dormindo agora), e a soma e a anotação são uma operação só: pedidos ao mesmo tempo não passam do teto.
- `descarregar` é só um pedido (veja a tabela): pode não descer; o log diz "pedido; pode nao descer se ...".
- Rodada 2, **não verificado em jogo**: `marcar`, `descarregar` e `ler` (só o build e os testes isolados da conta do nome e do comando); `initDimension` (`abrir=sim`) abrir o mundo pedido; que a cópia em voo do Hodgepodge some depois da falha; que o baú de y=250 sobreviva à gravação e à leitura do mundo 7; que a regra do mundo inteiro saia no `WorldEvent.Unload` do descarregamento forçado; o boot **sem** `-Dhoshiestar.porta.teste=true` ("comando não existe", sem ouvinte nem thread): só o teste isolado `desligado` o cobre.
