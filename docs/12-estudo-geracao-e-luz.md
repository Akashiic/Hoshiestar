# 12. Estudo da carga, geração e luz de chunk (etapa 2 da decisão 51)

> **Aviso de risco (bloco, tile, entidade):** este estudo trata de caminhos em que um chunk pode **sumir, voltar velho
> do disco, entrar duas vezes no mapa ou ser trocado por outro objeto**. Seis casos aparecem no código:
> (1) pôr um chunk numa coordenada já ocupada troca o objeto sem aviso (§2.5);
> (2) uma gravação em disco que falha perde o dado novo (§2.6); e o conserto ingênuo (devolver à fila) pode pôr a
> versão velha por cima da nova (§8.2);
> (3) a porta única pode pular um dos ganchos que guardam dados (a água do NeoStates, a camada funda da AkashicBellow,
> a cópia "em voo" do Hodgepodge) e aí o chunk volta incompleto (§3, R9 a R12);
> (4) gerar em paralelo sem as travas do §6 corta estruturas e mistura decorações (o `IntCache` inclusive, §6.1 +3);
> (5) um pedido aninhado da **mesma** coordenada, antes de o chunk entrar no mapa, roda a etapa 2 de novo e põe as
> entidades em dobro (R6);
> (6) uma porta que sempre espera a thread dona do mapa, sem as 3 exceções do Degrau B, trava o servidor, e a parada não
> salva o mundo (R8).
> O **código** desses casos foi lido e está marcado [V]. O **efeito no servidor** **não foi testado** em nenhum caso e
> está marcado [D] (dedução) ou [NV]. Os casos 5, 6 e o do `IntCache` foram reproduzidos **em modelo** (programa de
> teste com o código real do executor do Forge e do `IntCache`, fora do servidor; §10.3), não no servidor.

Data: 2026-12-06. Autor: `investigador` (Opus 5.5). Só estudo: nenhum código do Hoshiestar escrito, nenhum servidor
ligado, nada aberto em `config/` ou `plugins/`, nada commitado.
Corrigido na mesma data a partir de 17 achados do `revisor` e do `revisor-concorrencia`. Os achados que pediam
correção foram conferidos na fonte (comandos no §10.3, "Conferido na revisão"); as confirmações que os revisores
listaram (achados 10 e 17) não foram refeitas.

**Como ler.**
- [V] = verificado (código, bytes ou comando conferido). [NV] = não verificado. [D] = dedução de leitura, sem teste.
- As seis entradas são citadas por letra:

  | Letra | Entrada (em `/srv/hoshie/investiga/`) | Tema |
  |---|---|---|
  | A | `estudo2-pipeline.md` | caminho de carga, geração e luz |
  | B | `estudo2-moonrise.md` | agendador do Moonrise/Paper |
  | C | `estudo2-starlight.md` | Starlight e a luz |
  | D | `estudo2-bibliotecas.md` | bibliotecas e mods do admin |
  | E | `estudo2-geradores.md` | mods que geram mundo |
  | K | `estudo2-coleta.md` | coleta mecânica dos jars |

  "A §2.4" quer dizer seção 2.4 da entrada A. A linha de código citada é a que a entrada dá.
- "Conferido na consolidação" = comando que eu rodei para este relatório (lista no §10.3).
- Linhas do fork: workspace `/srv/hoshie/work/Crucible`, ramo `hoshiestar`, commit `ef3cc2f6`, árvore gerada
  `eclipse/cauldron` (A §1).
- **Bytes finais** = classes já transformadas por todos os mods, gravadas no dump do boot `srv52`
  (`/srv/hoshie/investiga/java21/srv52/RFB_CLASS_DUMP/Launch`). O `srv52` tem os mesmos 235 jars de mods da
  `base-68` (D §1, `cmp`). Também conferi que o `server.jar` das duas cópias tem o **mesmo conteúdo** (§10.1).
  Ressalva: o que os mods fazem com as classes também depende de `config/`, e o `config/` das duas cópias não foi
  comparado (§10.2).

Termos usados:
- **Chunk:** pedaço do mundo de 16×16 blocos.
- **Popular / decorar:** pôr minério, árvore e estrutura num chunk que já tem terreno.
- **Cascata:** escrever num chunk que ainda não existe e, com isso, gerá-lo; esse chunk popula outros, e assim por diante.
- **Mixin:** código que um mod injeta num método do jogo quando a classe carrega. **HEAD** é o começo do método.
- **Thread principal:** a thread do tick do servidor.
- **Porta única:** o ponto único de carga de chunk que o Degrau C entrega (decisão 54).

---

## 1. Resumo para o admin

1. Hoje um chunk entra no mapa do servidor por 3 lugares e sai por 1; a porta do Degrau C precisa cobrir os quatro.
2. Sem isso, um chunk pode ser posto em cima de outro e o velho some sem ser salvo (visto no código, não testado).
3. Quase tudo roda na thread do jogo; só ler e gravar no disco rodam à parte.
4. O Hodgepodge já faz "perto do jogador primeiro", adia a população em cascata (só depois que o tick começou: no boot, caso do D-29, não adia nada, e o terreno aninhado é sempre gerado) e já protege o chunk em gravação: não vamos refazer, a porta fica por baixo dele.
5. A porta não pode mudar o formato de métodos que oito mods já usam, senão o servidor não liga ou o mod para sem avisar.
6. Ela também tem de manter os avisos que guardam a água do NeoStates e o subsolo da AkashicBellow.
7. Do Moonrise (Paper) usamos ideias reescritas, não o código (é Java 25); no Degrau C entram 4 ideias, e a quinta (descarga em etapas) depende da pergunta Q4.
8. Luz: não mexer no Degrau C; uma luz mais rápida, sem mudar o mundo salvo, fica para depois do 1.0.
9. Gerar em paralelo depois do 1.0 pede antes pelo menos 10 consertos de estado que todos dividem.
10. Depois disso, a maioria dos minérios e plantas vai direto, um grupo precisa de ajuste (Thaumcraft, Twilight, Galacticraft...) e quatro mods ficam numa fila, um de cada vez.
11. Achado com risco de perder bloco: se a gravação de um chunk falhar, o dado novo some; cabe um conserto no fork, com duas regras (a gravação mais nova sempre ganha; falha permanente não pode prender a parada), §8.2.
12. Pergunta principal para você (§8, Q1): a porta roda só na thread do jogo, como os mods de hoje aguentam, ou as regiões carregam chunk sozinhas, como a arquitetura dizia?

---

## 2. Como o servidor carrega e gera chunk hoje (com o que o modpack já muda)

### 2.1 Por onde o chunk entra e sai do mapa

| Caminho | O que faz | Põe no mapa em | Evidência |
|---|---|---|---|
| `ChunkProviderServer.originalLoadChunk` | chunk dormente do Forge, disco síncrono ou gerador; põe no mapa, `onChunkLoad`, `ChunkLoadEvent`, vizinhos, população | `ChunkProviderServer.java:262-263` | A §2.1 [V] |
| Etapa 2 da carga assíncrona (`ChunkIOProvider.callStage2`) | entidades, `ChunkDataEvent.Load`, mapa, `onChunkLoad`, população; se a etapa 1 deu `null`, chama `originalLoadChunk` | `ChunkIOProvider.java:46-47` (ramo `null`: `:37-40`) | A §2.2 [V] |
| `CraftWorld.loadChunk(x,z,false)` e `regenerateChunk` | `chunkLoadPostProcess`: põe no mapa e popula, sem `ChunkLoadEvent` e sem guarda do Degrau B | `CraftWorld.java:301-302` | A §2.3 [V] |
| Fachada `loadedChunkHashMap` | `add`/`remove` públicos; qualquer mod pode inserir (o comentário cita o Mystcraft) | `thermos/wrapper/VanillaChunkHashMap.java:26,52,72` | A §2.3 [V]. Quem usa, nos bytes finais: 6 classes de mod leem a fachada (FoamFix `GhostBusterLogger`, IC2 `Util`, DragonAPI `ChunkRequestEvent` e `ReikaWorldHelper`, DH `LegacyLoadedTerrainPreparation`, Hodgepodge `ChunkGenScheduler`), só com `getValueByKey`/`containsItem`; nenhuma chama `add` ou `remove` [V, revisão: `grep -rl field_73244_f` e `javap -c` das 6 classes inteiras]. Limite: só nomes SRG no dump do `srv52`; reflexão e classes que não carregaram no boot: [NV] |
| **Saída** (`unloadQueuedChunks`) | até 100 por tick; `ChunkUnloadEvent`, `onChunkUnload`, salva, tira do mapa | `ChunkProviderServer.java:570-571` | A §2.1 [V] |

`provideChunk` sempre carrega ou gera um chunk ausente na cópia, porque `loadChunkOnRequest: true`
(`/srv/hoshie/base-68/Crucible.yml:6`) (A §2.1 [V]).

### 2.2 O que roda em cada thread

| Trabalho | Thread | Evidência |
|---|---|---|
| Leitura do disco, NBT e montagem do `Chunk` (etapa 1). Nos bytes finais também roda código de mod aqui: `hodgepodge$loadInFlight` e `chunkapi$readChunkFromNBT` com os gerenciadores do EndlessIDs e da Bellow | "Chunk I/O Executor Thread-N" | `AnvilChunkLoader.java:101-131,427-470`; `ChunkIOProvider.java:18-33` (A §2.2; D §2.3) [V] |
| Gravação do chunk | "File IO Thread" | `AnvilChunkLoader.java:249,253-284` (A §2.2) [V] |
| `level.dat` e dados extras | "SaveRelief IO" | `SaveIO.java:329` (D §3.1) [V] |
| Entidades, tiles, eventos, entrada no mapa, população, luz, descarga | principal (quase sempre: thread de fora de plugin também carrega chunk, R8) | A §2 [V] |

Outros fatos:
- A carga assíncrona só é usada pelo `PlayerManager`; todo outro pedido é síncrono
  (`PlayerManager.java:408,441,455,461`, A §2.2 [V]).
- O pool de leitura tem `max(1, teto(jogadores ÷ 50))` threads (`ChunkIOExecutor.adjustPoolSize`, conferido na
  consolidação [V]).

### 2.3 A geração e a população

1. **Terreno:** `originalLoadChunk` chama `currentChunkProvider.provideChunk` (`ChunkProviderServer.java:246`). No
   Overworld isso monta o terreno, roda cavernas e estruturas (`MapGen*`) e chama `generateSkylightMap()`
   (`ChunkProviderGenerate.java:212-241`).
   - Nos bytes finais, a DragonAPI dispara `ChunkGenerationEvent.fire` logo depois disso (A §3.1, javap offset 165 [V]).
2. **Entrada no mapa e `onChunkLoad`:** a AkashicBellow gera aqui a camada abaixo de y=0 (`DeepGen.onChunkLoad`/`afterChunkLoad`)
   (A §3.1; D §3.1 [V]).
3. **População:** é disparada pelos vizinhos (`Chunk.java:1183-1206`).
   - O chunk (x,z) é populado quando (x+1,z), (x,z+1) e (x+1,z+1) existem.
   - Popular (x,z) decora os chunks x..x+1, z..z+1, por causa do deslocamento de +8 blocos (A §3.1 [V]).
4. **Ordem dentro de `populate`** (`ChunkProviderServer.java:421-467`), A §3.2 [V]:
   - luz inicial (`func_150809_p`);
   - `BlockFalling.fallInstantly = true` (campo estático);
   - estruturas, lagos, masmorras, `biome.decorate`, que nos bytes finais a DragonAPI troca;
   - animais;
   - populadores Bukkit;
   - `GameRegistry.generateWorld` (os `IWorldGenerator` de mods), que a DragonAPI intercepta gerador a gerador, com a CoFH em volta;
   - `setChunkModified`.
5. **Ordem dos geradores de mod:** `generateWorld` percorre um `HashSet`. A lista por peso é calculada e nunca usada
   (`GameRegistry.java:66,123`). A ordem depende do hash (A §3.2 [V]). Se isso muda o mundo entre boots: [NV].

**Estado compartilhado na geração** (impede gerar em paralelo sem módulo):
- campos de instância do gerador (`rand`, ruído; `ChunkProviderGenerate.java:212-219`);
- `MapGenBase.rand`; `MapGenStructure.structureMap` (um `HashMap`; nos bytes finais o Hodgepodge troca por `Long2ObjectOpenHashMap`, sem trava, D §2.1);
- `BiomeDecorator`: um por bioma, e os biomas valem para todos os mundos (`BiomeDecorator.java:35-37,130-133`);
- `IntCache` (`static synchronized`, mas **não** isola as threads: §6.1, linha +3);
- `BlockFalling.fallInstantly` (estático);
- `GameRegistry`.

Fontes: A §3.3 [V].

Detalhe sobre `fallInstantly`: o Crucible escreve `BlockSand.fallInstantly` (`ChunkProviderServer.java:434,459`),
mas `BlockSand` herda de `BlockFalling` e não declara o campo de novo. É **uma flag só** (conferido na consolidação [V]).

### 2.4 A cascata

- **Como acontece.** Árvores grandes, estruturas e geradores de mod escrevem fora do 2×2. Com `loadChunkOnRequest: true`
  (e forçado durante `generateWorld`, `GameRegistry.java:120-121,141`), `setBlock` → `provideChunk` → gera o vizinho
  → popula o vizinho → ... Tudo na mesma pilha da thread principal (A §3.4 [V]).
- **"Already decorating!!".** O Crucible trocou essa exceção por uma `ReentrantLock` (`BiomeDecorator.java:71,101-140`).
  - Outra thread espera até ~10 s e derruba o servidor.
  - A **mesma** thread entra de novo e sobrescreve `chunk_X`, `chunk_Z`, `currentWorld` e `randomGenerator` sem
    restaurar nada (`:130-136`).
  - Dedução [D]: a decoração de fora continua com as coordenadas do chunk de dentro. Sem teste (A §3.4; B §4.6).
- **O Hodgepodge adia a população aninhada, mas só depois que o tick começou.** A condição é "profundidade de população
  maior que 0 **e** tick já começou" (`MixinChunkProviderServer_DeferPopulation.java:35`, conferido na revisão [V]). Aí o
  chunk vai para a fila dele. Durante o boot (o caso do D-29) ele não adia nada. A geração de terreno aninhada continua
  sempre (`MixinChunkProviderServer_DeferPopulation.java:20-21,32-46`, A §3.4 [V]).
- **Dados do projeto:**
  - D-29: árvore do Thaumcraft travou o boot por mais de 27 min;
  - D-10: 66% da CPU no ruído do Galacticraft num mundo novo;
  - D-33: carregar chunk já gerado roda geradores de estrutura.

### 2.5 Risco de chunk duplicado ou trocado (bloco)

- **Fato [V]:** pôr um chunk numa coordenada ocupada **substitui o objeto em silêncio**. O mapa ainda soma 1 ao tamanho
  (`VanillaChunkHashMap.java:52-58`; `ChunkBlockHashMap.java:206-243`, A §2.4).
- **Dupla carga [D]:**
  - `callStage2` e `chunkLoadPostProcess` inserem sem conferir se o chunk já está no mapa.
  - Exemplo: um plugin chama `loadChunk(x,z,false)` enquanto o mesmo chunk espera na fila assíncrona. Ficam dois
    objetos na lista, e o primeiro nunca recebe `onChunkUnload` (A §2.4).
- **`regenerateChunk` [D]:**
  - A descarga do começo só entra na fila e pode nem acontecer (`CraftWorld.java:214-219`).
  - Em seguida o chunk novo é posto por cima do velho. O velho perde o lugar sem `onChunkUnload`.
  - Depois a fila pode descarregar o chunk **novo** (`CraftWorld.java:232-250`; `ChunkProviderServer.java:529-571`).
- Quem no modpack chama esses caminhos: [NV].

### 2.6 Risco na gravação em disco (bloco)

- **A 1.7.10:** `writeNextIO` tira o chunk da lista de pendentes **antes** de gravar
  (`AnvilChunkLoader.java:265-266`). Se a gravação dá erro, só imprime a pilha (`:271-281`) (B §4.7 [V]).
- **O Hodgepodge (`FIX_CHUNK_LOAD_DURING_SAVE`):** mantém o chunk "em voo" visível até gravar. Mas o `@Inject` no
  RETURN dele também roda depois de uma falha e apaga a cópia em voo (`MixinAnvilChunkLoader_LoadDuringSave.java:60-72`)
  (B §5 [V]).
- **Resultado [V código, efeito NV]:** depois de uma falha de escrita, o dado novo some da memória e a próxima carga
  lê a versão velha do disco.
- **No Moonrise**, a gravação que falhou fica no mapa ("para tentar evitar perda de dado",
  `MoonriseRegionFileIO.java:1339`) (B §2.7 [V]).

### 2.7 Custo medido (sem medição nova)

| Dado | Valor | Fonte |
|---|---|---|
| Disco, carga, geração, luz e salvamento (união revisada) | 2,90% do tick = 2,44 ms | `docs/pesquisa/perfil-producao.md:325,330` |
| `loadChunk`; população dentro dele | 1,72%; 1,08 | `perfil-producao.md:224-226` |
| Luz total; fora da carga e da população | 1,34%; 0,56 | `perfil-producao.md:330` (revisão) |
| `ChunkGenScheduler` do Hodgepodge | 0,33% | `perfil-producao.md:229` |
| Pico da janela 0 (exploração) | carga 7,0 s, luz 7,1 s; tick máximo 1.375 ms | `perfil-producao.md:273,280-281` |
| Carga sintética T3 | 3.813 cargas de chunk novo, 3.372 com pilha do Hodgepodge | `DIAGNOSTICO.md:445-447` |

Leitura (A §8): no regime normal o ganho direto é pequeno (cerca de 3% do tick). A porta vale pelos picos de
exploração, pela segurança do mapa e por preparar a geração em paralelo. Os números são de produção com 8 jogadores,
numa amostra de 10 min.

---

## 3. O que o modpack já traz: aproveitar, não refazer, conflitos

### 3.1 Por biblioteca ou mod

O padrão de cada opção vem do código, não de `config/`. O valor efetivo na cópia é [NV], salvo quando os bytes finais
mostram o mixin aplicado ou ausente.

| Jar | O que faz no caminho de chunk | Nos bytes finais | Fonte |
|---|---|---|---|
| **Hodgepodge 2.8.10** `THROTTLE_CHUNK_GENERATION` | `@Overwrite` de `PlayerManager.updatePlayerPertinentChunks`. Fila com prioridade por distância e orçamento por tick (padrão 20 ms e 4 chunks por jogador). População só com terreno 3×3. Adia a população aninhada (só depois que o tick começou, §2.4) | sim | A §5.1; B §5 [V] |
| Hodgepodge `FIX_CHUNK_LOAD_DURING_SAVE`, `FIX_CHUNK_SAVE_QUEUE`, `SPEEDUP_CHUNK_COMPRESSION` | carga durante a gravação; fila de gravação sem chunk esquecido; compressão | sim | D §2.1 [V] |
| Hodgepodge `FIX_TOO_MANY_ALLOCATIONS` em `chunkExists` | um objeto de coordenada **por mundo**, gravado **fora** da trava | sim | D §2.1 [V] |
| Hodgepodge `FAST_RANDOM`, `NUKE_LONG_BOXING`, `SPAWN_CONTEXT` | estado por instância de gerador; contexto de spawn **por mundo** durante a população | sim | D §2.1, §6.2 [V] |
| Hodgepodge `SPEEDUP_CHUNK_UNLOAD` (protege da descarga o chunk na fila do agendador) | excluído sob Bukkit | **não** | A §5.1 [V, ausente do dump] |
| Hodgepodge `ENTITY_CHUNK_LOAD_GUARD_BUKKIT` | — | **não** (D-71; motivo [NV]) | A §5.1 |
| Hodgepodge `OPTIMIZE_WORLD_UPDATE_LIGHT` | mira o invólucro de 4 argumentos | definido, **nunca chamado** | A §4.2; C §6 [V] |
| Hodgepodge `THREADED_WORLDDATA_SAVING` | `level.dat` em thread | **não** (opção desligada? [NV]) | D §2.1 |
| **ChunkAPI 0.8.4** | assume `writeChunkToNBT`/`readChunkFromNBT` com inject no HEAD que **cancela sempre** (fonte da tag 0.8.4: `ci.cancel()` e `cir.setReturnValue` sem condição) | sim | D §2.3; conferido na consolidação [V] |
| **DragonAPI** | `ChunkGenerationEvent.fire` em `originalLoadChunk`; intercepta `populate`, cada `IWorldGenerator` e `biome.decorate`; assume o corpo de `func_147451_t` (luz) | sim | A §5.2; C §6 [V] |
| Akashic **DragonAPI-ChunkGeneration-Runtime-Fix** | move o `fire` para depois do `ASTORE`; erro fatal se não houver **exatamente um** | sim | D §3.1 [V] |
| **CoFH** | pré e pós `generateWorld`; `populatingChunks` estático | sim | A §5.2; E §3 G2 [V] |
| **CoreTweaks** | `fixHeightmapRange` (`Chunk`); `lightFixStare` (`World`) | sim, os dois | C §6 [V] |
| **GTNHLib, UniMixins, lwjgl3ify, GeckoLib** | nada em classe de mundo ou chunk; a GTNHLib só põe uma fila no `MinecraftServer` (roda na principal) | — | D §2.2 [V] |
| **AkashicBellow** (admin) | HEAD e RETURN de `onChunkLoad` (camada funda); `@WrapMethod` de `populateChunk`; `setLightValue`; `loadEntities`; gerenciador no ChunkAPI. Em `gen/` só lê chunk já carregado | sim | D §3.1 [V] |
| **NeoStates** (admin) | água "alagada" guardada pelo `ChunkDataEvent.Save/Load` (**não** usa o ChunkAPI); `WeakHashMap` estático sem trava | sim | D §3.2 [V] |
| **PlayerChunkAsync** (admin) | `@Redirect` do `provideChunk` dentro do corpo **já reescrito pelo Hodgepodge** (`require=0`) | sim, os dois aplicam juntos | D §5 [V] |
| **SaveRelief** (admin) | `saveAllChunks` HEAD antes da guarda do Degrau B; thread própria | sim | D §3.1 [V] |
| **Mirai (Distant Horizons)** | pede `loadChunk` do 3×3 na principal, no fim do tick, com orçamento de 15 ms | — | D §2.5 [V] |
| **ftbchunks** | carga forçada por `ForgeChunkManager` | — | D §2.4 [V] |
| **DimDoors-Chunk-Gate** (admin) | `ChunkGate.ensureLoaded` chama `loadChunk`/`provideChunk` **por reflexão** | — | D §3.1 [V] |

### 3.2 Mesmo método com vários donos (bytes finais)

| Método | Donos, na ordem do bytecode | Risco para a porta |
|---|---|---|
| `PlayerManager.func_72685_d` | Hodgepodge `@Overwrite` → PlayerChunkAsync `@Redirect` | se o corpo do Hodgepodge mudar, o PlayerChunkAsync desliga em silêncio |
| `ChunkProviderServer.originalLoadChunk` | DragonAPI `fire` (offset 165) → observador Hoshiestar (`:264`, offset 307) → Hodgepodge `trackUnpopulated` (offset 495) | forma do bytecode (R14) |
| `ChunkProviderServer.populate` | Hodgepodge `@WrapMethod` → DragonAPI | forma do método inteiro |
| `Chunk.func_150807_a` (setBlock interno) | NeoStates, Bellow, ChromatiFixes, DragonAPI, observador Hoshiestar | NeoStates e Bellow rodam antes do observador |
| `Chunk.populateChunk` | Bellow por fora → EtFuturum por dentro | — |
| `AnvilChunkLoader` | Hodgepodge, ChunkAPI e Bellow em métodos diferentes | três donos na classe |

Fonte: D §5 [V]. A ordem de `originalLoadChunk` foi corrigida na revisão por `javap -p -c` do `ChunkProviderServer` nos
bytes finais (D §5 punha o observador por último; §10.1).

### 3.3 Aproveitar sem refazer

- **Fila e orçamento:** o `ChunkGenScheduler` do Hodgepodge já faz parte da decisão 43(f), com prioridade e orçamento,
  e adia a população em cascata depois que o tick começou (A §5.1; §2.4). A porta fica **por baixo** dele: ele continua chamando `provideChunk`,
  `populate` e `loadChunk`, que passam pela porta (A §6.3-6).
- **Carga durante a gravação:** já resolvida pelo Hodgepodge. A porta **passa por ela** (R9), não a refaz (B §6 item 13).
- **Padrões dos mods do admin:**
  - "existe no disco? então adia" (PlayerChunkAsync);
  - a janela 3×3 com fila da Bellow (`DeepRegion`/`DeepDecorator`, E §4);
  - o cliente por reflexão do `ChunkGate`.
- **Um ponto de dedução [D]:** "reaproveitar" o Hodgepodge aqui quer dizer conviver com ele. Copiar o código dele ou
  chamá-lo direto do fork criaria dependência de um jar de mod, o que a decisão 23 evita.
- **Quatro orçamentos independentes no mesmo tick:** Hodgepodge (20 ms), Mirai (15 ms), Bellow (10 ms) e NeoStates
  (2 ms) (D §6.2 [V]). A porta não deve somar um quinto sem coordenar.

### 3.4 Para o admin: SaveRelief e Hodgepodge (D §9 Q1)

- A SaveRelief procura a classe do Hodgepodge num caminho que mudou na 2.8.10 (`SaveReliefCore.java:84`). Por isso
  nunca cede o `level.dat` ao Hodgepodge [V].
- No `srv52` não há gancho duplo [V].
- Se o `threadedWorldDataSaving` do Hodgepodge (padrão `true`) for ligado, por exemplo por um `hodgepodge.cfg`
  regenerado, os dois gravam o `level.dat` [NV].
- Recomendação de D: corrigir o caminho na SaveRelief, que é mod do admin.

---

## 4. Moonrise e o agendador do Paper/Folia

Fontes:
- Moonrise commit `c974e16e` (branch `mc/26.3`, Java 25);
- leafpile tag `v1.3.3` = `468be4b9`.

Nada de código foi copiado para cá; as peças estão descritas em palavras.

### 4.1 As peças (B §2)

| Peça | Como funciona | Evidência |
|---|---|---|
| Registro por chunk (`NewChunkHolder`) | guarda a etapa atual, a etapa pedida, quem espera o chunk e quem o usa | B §2.1 [V] |
| Espera por vizinhos | o chunk anota no vizinho "estou esperando você" e não cria tarefa; quando o vizinho termina, agenda quem esperava | `ChunkTaskScheduler.java:737-754`; `NewChunkHolder.java:1478-1519` [V] |
| Travas por área (`ReentrantAreaLock`) | só para mexer no registro, presas por pouco tempo; o trabalho pesado roda sem trava | B §2.4(a) [V] |
| Fila por área de escrita (`AreaDependentQueue`) | cada tarefa declara até onde escreve; só vai para o pool quando é a primeira em toda a área; nenhuma thread fica parada esperando. Uma tarefa já liberada para o pool, mas ainda não começada, volta a esperar se outra entrar na frente dela numa das posições | `AreaDependentQueue.java:397,420`; volta a esperar: `:202-216,364-381` [V] |
| Raio de escrita por etapa | decoração = 1 chunk, luz = 2; raio infinito é recusado | `ChunkTaskScheduler.java:121-130`; `ChunkUpgradeGenericStatusTask.java:52` [V] |
| "Pode descarregar?" | lista de motivos em texto (ticket, vizinho gerando, gravação pendente...) | `NewChunkHolder.java:701-755` [V] |
| Descarga em 3 etapas | marca sob trava, salva sem trava, confere de novo sob trava; se algo carregou no meio, não remove | `ChunkHolderManager.java:1164-1316` [V] |
| Detector de recursão | lança erro se a thread pede uma carga enquanto já segura a trava de agendamento (ou a de ticket) daquela área, isto é, de dentro da seção crítica do próprio agendador. **Não** é regra contra carga dentro de carga | `ChunkTaskScheduler.java:366-372` [V] |
| Callbacks | sempre na thread principal, "não confiamos no callback" | `NewChunkHolder.java:1358-1367` [V] |
| Disco | lê da gravação pendente; junta gravações repetidas; guarda a gravação que falhou | `MoonriseRegionFileIO.java:788-817,492-528,1339` [V] |

**Dois fatos da história do código (B §2.10 [V]):**
- `22e7dd0` (2025-09-25) tirou a opção `populationGenParallelism`. Desde então a decoração roda **sempre** em
  paralelo, limitada por área. Isso esclarece a nota da decisão 44.
- `be446a3` (2026-10-17): peças de *stronghold* e de fortaleza do Nether guardavam estado estático e se corrompiam
  quando geradas ao mesmo tempo. A correção foi uma trava global por tipo de estrutura. **A 1.7.10 tem o mesmo estado
  estático** (`StructureStrongholdPieces:36-37`, `StructureNetherBridgePieces:16-17`, B §4.5 [V]).

### 4.2 O que muda na 1.7.10 (B §4 [V])

- **Não há etapas.** São três estados na prática: só terreno, decorado, decorado com luz (`Chunk.java:63,1186`).
- **O chunk entra no mundo antes de ser decorado** (`ChunkProviderServer.java:262` antes de `:299`). Isso contraria a
  43(a) como a 1.7.10 é hoje.
- **Não há raio de escrita declarado.** Gerador de mod escreve onde quer (§6).
- **O gerador de terreno não aguenta duas threads** (campos de instância, §2.3).

### 4.3 O que se transporta (B §6), com custo e risco

| # | Ideia | Para quando | Custo | Risco | Veredito |
|---|---|---|---|---|---|
| 1 | Registro mínimo por chunk | Degrau C | médio | médio | adaptar |
| 2 | Lista de motivos "pode descarregar?" | Degrau C | baixo | baixo | adaptar; cada motivo vira texto para o observador |
| 3 | Descarga em 3 etapas | Degrau C, se a porta cuidar da descarga (pergunta Q4) | médio | **alto** | só o padrão, com revisão de concorrência |
| 4 | Detector de recursão | Degrau C | baixo | baixo | adaptar a ideia: a porta **registra** a reentrada, não recusa (a cascata é legítima hoje). O detector do Moonrise mira outra coisa (§4.1); o pedido aninhado da mesma coordenada tem regra própria (R6) |
| 5 | Callbacks na thread principal | Degrau C | baixo | baixo | manter como já é (`finishActive`) |
| 6 | Trava por área | depois do 1.0 | médio | alto | não agora; dá para reescrever no Java 8 com `ConcurrentHashMap` |
| 7 | Fila por área de escrita | depois do 1.0 (43d) | alto | alto | a ideia mais valiosa, mas só serve se o núcleo **impuser** o raio aos geradores de mod |
| 8 | Espera por vizinhos | depois do 1.0 (43b) | alto | alto | adaptar para terreno, decorado e luz |
| 9 | Terreno em paralelo | depois do 1.0 (43c) | muito alto | muito alto | não se transporta de forma genérica; só com um gerador por thread ou uma trava por provedor |
| 10 | Trava global por tipo de estrutura (`be446a3`) | com a 43(e) | baixo | baixo | adotar (stronghold, fortaleza e o que o §6 listar) |
| 11 | Filas por jogador com limite de taxa | — | — | conflito se refizer | **não refazer** (Hodgepodge e PlayerChunkAsync) |
| 13 | Ler da gravação pendente | — | — | — | **já existe** (Hodgepodge) |
| 14 | Guardar a gravação que falhou | segurança do mundo | médio [D] | médio (convive com 3 mixins do Hodgepodge; reenfileirar sem regra traz versão velha ou parada sem fim) | candidato a patch no fork, com as regras do §8.2 |
| 17 | Derrubar o servidor em erro de geração | política | baixo | médio | decisão do admin |

**Por que não usar o código:**
- O Moonrise (`buildSrc/.../common-conventions.gradle.kts:15,35`) e o leafpile
  (`build-logic/src/main/kotlin/leafpile.library.gradle.kts:29-31`, `target(25)`, conferido na revisão) miram o Java 25
  e usam `VarHandle` e classes do Minecraft 26.3.
- O Hoshiestar está em bytecode 52 até o passo 0 dizer outra coisa (decisão 57).
- A adaptação seria quase uma reescrita (B §7).

**Folia:**
- O Folia usa o mesmo sistema e troca a fila da principal por filas de região.
- O próprio Moonrise avisa que, com várias "threads principais", a carga tem de ser toda assíncrona para não travar
  uma região esperando a outra (`ChunkTaskScheduler.java:514-516`, B §3 [V]). Isso pesa na pergunta Q1 (§8).

---

## 5. Starlight e a luz

Fontes:
- Starlight `cca03d62` (Minecraft 1.20.4);
- Supernova `f448da1a`;
- Lumi `9bcb6160`;
- o Starlight embutido no Moonrise.

### 5.1 Como o Starlight funciona (C §2-§4 [V])

- **Busca em largura (BFS) com fila de `long`** (`StarLightEngine.java:1055-1058`). Não cria um objeto por bloco.
- **Antes de ler o bloco, olha o nível do vizinho.** Se o vizinho já está claro o bastante, pula sem ler
  (`:1143-1146`). A opacidade fica em cache por tipo de bloco.
- **Queda de luz:** zera o que dependia da luz que saiu e devolve as fontes à fila (`:1292`, `:1569-1572`).
- **Área:** escreve luz no máximo **1 chunk** em volta e lê até **2** (`setupCaches`, `:172-207`). O Moonrise declara
  raio 2 para a etapa de luz e a agenda pela mesma fila por área (`StarLightInterface.java:894-897`). Isso fecha uma
  pendência de B.
- **`SWMRNibbleArray`:** uma cópia para o único escritor e outra para os leitores. A publicação copia a versão do
  escritor para a dos leitores sob `synchronized`, mas o leitor lê sem trava e no mesmo vetor; durante a cópia ele pode
  ver metade velha e metade nova (`SWMRNibbleArray.java:52-57,328-355,401-412`).
  - A versão do Moonrise usa `VarHandle`, que **não entra em bytecode 52** (C §2).

### 5.2 A luz neste servidor hoje

- **Síncrona.** Todo `setBlock` chama a checagem de luz (`World.java:847`).
- **A fila `int[32768]` é uma só por mundo** e não aceita reentrada (`World.java:175,308`) (C §3 [V]).
- **A luz assíncrona do PaperSpigot está desligada e nunca seria usada:**
  - `use-async-lighting: false` (`spigot.yml:86`);
  - em `WorldServer`, a condição `isModded` dá sempre falso (`World.java:438-442,4999`; `WorldServer.java:897-931`).
  - Recomendação: não ligar (A §4.3 [V]).
- **O que está ativo na luz** (bytes finais, C §6 [V]):
  - a DragonAPI assume o corpo de `func_147451_t`;
  - CoreTweaks `fixHeightmapRange` e `lightFixStare`;
  - a Bellow em `setLightValue` e nas seções fundas (`defaultRequire: 1`: se a injeção falhar, o boot cai);
  - o ChunkAPI grava a luz no disco, com as mesmas chaves do vanilla.
- **O modpack não acelera o laço da luz:** o mixin do Hodgepodge está inerte (§3.1).
- **Muitos mods mexem na luz por posição ou direto no `NibbleArray`** (o array de meio byte por bloco onde a luz fica):
  - 224 classes em 58 jars declaram `getLightValue` por posição;
  - 43 classes em 16 jars declaram `getLightOpacity` por posição;
  - NeoStates, Bellow, ChunkAPI, AE2, CoFH/MFR, Galacticraft, AmunRa, TwilightForest e ATM-Family escrevem direto
    (C §5-§6, contagem por script [V]).
  - Quantas dessas classes leem tile entity: [NV].

### 5.3 O que se transporta (C §7)

| Ideia | Serve? | Por quê |
|---|---|---|
| BFS que só lê o bloco quando o vizinho pode mudar; queda que devolve as fontes | sim, depois do 1.0 | muda só o corpo da sobrecarga de 6 argumentos e grava no mesmo `NibbleArray`; DragonAPI, Bellow e NeoStates continuam valendo |
| Fila por thread em vez da `int[32768]` por mundo | sim | já previsto (M15) |
| Luz de chunk novo como tarefa que escreve no 3×3, com exclusão de 2 chunks | sim, junto da 43 | troca o `func_150809_p` coluna a coluna; precisa manter `isLightPopulated` e o `generateSkylightMap`, que o CoreTweaks altera |
| Opacidade em cache por tipo de bloco | em parte | 43 classes têm opacidade por posição |
| Cópia separada para leitura (SWMR) | não agora | os mods escrevem direto; a segunda cópia ficaria diferente da primeira |
| Luz para seções vazias | não | muda o formato (`Chunk.java:775-778`; `AnvilChunkLoader.java:324`) |
| Motor de luz em thread separada | não sem foto tirada na principal | luz por posição pode ler tile entity; as entradas de luz não têm guarda do Degrau B (M15 aberta) |

### 5.4 Risco para o mundo salvo (C §8)

- **A luz não cria nem apaga item, energia ou bloco.** Dá para recalcular. O único cuidado é o formato salvo.
- **Ideias "sim":** formato **igual** ao de hoje. Desligar o interruptor volta ao motor vanilla sem tocar no mundo.
- **Port completo:** formato novo, com chaves próprias e uma marca de versão. Os chunks gravados assim ficam
  dependentes da marca. É difícil de desfazer; não recomendado.
- **Supernova:** grava chaves próprias pelo ChunkAPI, o que é reversível segundo o código.
  - Neste servidor é hipótese [NV]: não trata Bukkit, cancela `setLightValue` e ignora a opacidade por posição.
  - Não está no modpack.

### 5.5 Opções (C §9)

- **A:** não mexer na luz no Degrau C (recomendada).
- **B:** patch no fork depois do 1.0, junto da 43, com interruptor.
- **C:** o admin testa o Supernova numa cópia. É mod de terceiro, não entrega do Hoshiestar.
- **D:** port completo. Não.

---

## 6. Mods que geram mundo

### 6.1 Consertos globais antes de qualquer paralelo

E lista 7 (G1 a G7): **toda população passa por eles**, então sem eles toda população continua em série. Juntando A, B
e D aparecem mais 3 (linhas "+1" a "+3"), que são estado de população, de terreno ou de estrutura. A lista fica com
**pelo menos 10**.

| # | Estado | Evidência |
|---|---|---|
| G1 | DragonAPI `WorldGenInterceptionRegistry`: um `HashMap` único com cada `setBlock` da população. O ChromatiCraft registra o observador sem condição | E §3 [V] |
| G2 | CoFH `WorldHandler.populatingChunks` (estático, sem trava) | E §3 [V] |
| G3 | `world.rand` e `setRandomSeed`, usados na população e no tick | E §3 [V] |
| G4 | fonte de biomas do mundo (`BiomeCache`, `GenLayer`); a `GenLayer` do Galacticraft fica num campo estático | E §3 [V chamadas; NV conserto] |
| G5 | `BlockFalling.fallInstantly` (uma flag estática, §2.3) | E §3; conferido na consolidação [V] |
| G6 | instâncias únicas para o servidor inteiro: um `BiomeDecorator` por bioma, cada `IWorldGenerator` registrado uma vez | E §3; A §3.3 [V] |
| G7 | efeitos fora do chunk: spawn, `MapStorage`, eventos (ouvintes de `PopulateChunkEvent` em 16 jars), contador de recursão do Hodgepodge | E §3 [V existência; NV lista completa] |
| +1 | contexto de spawn do Hodgepodge, **um por mundo** durante a população | D §6.2 [V] |
| +2 | peças estáticas de stronghold e fortaleza (o caso do `be446a3`) | B §4.5 [V] |
| +3 | `IntCache`: `static synchronized` **não basta**. `resetIntCache` devolve à lista livre os vetores que outra thread ainda usa, e o próximo pedido os entrega de novo; duas threads (por exemplo duas dimensões, cada uma com a trava do seu provedor) gravam no mesmo vetor: bioma errado no chunk novo ou queda com id inválido. A trava por provedor não cobre, porque o `IntCache` é um só para a JVM. O `FAST_INT_CACHE` do Hodgepodge (que troca o corpo; o próprio mod chama o original de "non-threadsafe", `fastload/intcache/MixinIntCache.java:15-16`; padrão `false`, `SpeedupsConfig.java:73-76`) **não está nos bytes finais**: o corpo é o vanilla. Também o `GameRegistry` (`HashSet`, cache estático) | `IntCache.java:15-73`; `WorldChunkManager.java:73,121,160,189,228`; `javap` do `IntCache` no dump: 0 referências a `FastIntCache` [V código, revisão]; reproduzido em modelo (§10.3); efeito no servidor e valor da opção em `config/`: [NV]. A §3.3 dizia outra coisa (§10.1) |

### 6.2 A janela de escrita e o +8 (E §4)

- Um gerador **sem** +8 escreve para oeste e norte (chunk x−1).
- Um gerador **com** +8 e peça grande escreve para leste e sul (chunk x+2).

| Janela | Sem +8 cabe se | Com +8 cabe se |
|---|---|---|
| 2×2 vanilla | raio 0 | raio ≤ 8 |
| 3×3 centrada (x−1..x+1) | raio ≤ 16 | raio ≤ 8 |
| 4×4 (x−1..x+2) | raio ≤ 16 | raio ≤ 24 |

- Peças grandes com +8, que só cabem na 4×4: poço de óleo do BuildCraft, árvore oca do Twilight e portal do
  Netherlicious (E §4 [V]).
- Custo da 4×4: 16 chunks com terreno por decoração, e menos decorações ao mesmo tempo [D].
- **Há divergência** (ver §10.1): a decisão 43(d), o Moonrise e a Bellow usam 3×3. A pergunta vai para o admin (§8, P-A).

### 6.3 Tabela por mod

Classe, supondo os consertos do §6.1 prontos:
- **(a)** paralelo direto;
- **(b)** paralelo com módulo ou correção embutida;
- **(c)** fila em série pela porta.

Fonte: E §5 e §6.

| Mod | O que pesa | Classe |
|---|---|---|
| DragonAPI | G1; `Random` estático na retrogeração | conserto global |
| CoFH Core | G2; recursos por config [NV] | conserto global + (a) |
| **ChromatiCraft** | estrutura em chunk até 64-96 blocos longe; cache em arquivo; `world.rand`; 5 threads próprias de pré-cálculo | **(c)** |
| **DimDoors**, bolsões | montagem que força carga de chunk (`ChunkGate`) | **(c)** |
| **OreSpawn** | contador estático `recently_placed`; estruturas enormes | **(c)** |
| **Fossils**, gerador `WorldGenMiscStructures` (estruturas fixas) | registrado sem condição de dimensão (`Revival.java:136`). Com `generateMoai` ligado (valor efetivo [NV]), em **todo** chunk que ele popula, **em qualquer dimensão, inclusive o Overworld**, carrega os chunks das posições de bloco fixas (−70,−70) e (−80,−120) e só **depois** confere a dimensão (`WorldGenMiscStructures.java:32,86,105`; nos bytes finais, `javap` offsets 717-722 antes de 730) | **(c)** em toda dimensão (a fila em série é por gerador, §6.3 "Outros pontos") |
| Thaumcraft | sem +8; monte até x+2; mapa na instância; dado "Temple" do mundo; `world.rand`; risco D-29 (precisa de limite de tempo) | (b) |
| Twilight Forest | árvore oca de raio 24 (x−1..x+2); `world.rand` nas estruturas | (b) |
| Galacticraft, ExtraPlanets, AmunRa | estado no provedor; `HashSet` estático (AmunRa); `static initialized` (ExtraPlanets) | (b); ExtraPlanets [NV no detalhe] |
| EtFuturum | troca o End; estruturas com +8 (tamanho [NV]) | (b) [NV] |
| Torre do Wizardry | sem +8, tamanho [NV] | (b) [NV] |
| Witchery (evernife) | `world.rand` e `setRandomSeed` | (b) |
| TConstruct | `Random` na instância do singleton; ilha até x+2 | (b) |
| BuildCraft | poço de raio 16 com +8 | (b), precisa da 4×4 |
| AE2 | fila do `TickHandler` sem trava (o meteoro escreve só no próprio chunk) | (b), só a fila |
| MatterOverdrive, Netherlicious, AM2, Draconic, CustomNPC+ (spawn), Limbo e portais do DimDoors, Deep Dark (ExtraUtils), os outros geradores do Fossils (Academy, Shipwreck e os de minério e planta, `Revival.java:123-138`; classe de E, sem análise própria de cada um) | `Random` na instância, estático regravado ou spawn | (b) |
| AkashicBellow (admin) | janela 3×3 pronta; `depth` e `deferred` estáticos | (b), o admin adapta |
| IC2, Pam's, Forestry/Binnie, Botania, ATM-Family (admin), lírios do ExtraUtils, minério e planta no padrão vanilla (chisel, Eln, IE, IU, Mekanism, BigReactors etc.) | escrita presa à área; sem estado próprio [V pelo grep do deslocamento; o raio de cada um é NV] | (a) |
| **MineFactoryReloaded** | gerador da CoFH (`IFeatureGenerator`, registrado por `WorldHandler.registerFeature`: `javap` de `MineFactoryReloadedCore`, offset 107), então passa pelo G2. A árvore de borracha gigante (`WorldGenMassiveTree`; chance pequena, só nos biomas da config) nasce em `chunk×16 + 0..15`, **sem +8**, com tamanho proporcional à escala (`MineFactoryReloadedWorldGen.java:31-46,61-72`; `WorldGenMassiveTree.java:417-422`). Ela grava **direto nas seções** dos chunks que pega por `getChunkFromBlockCoords` (carrega ou gera o vizinho e não passa por `setBlock`) (`WorldGenMassiveTree.java:486-511`); por isso, dedução [D]: essas escritas escapam do observador do Degrau B e da interceptação da DragonAPI. Lagos de lodo e esgoto: origem em `chunk×16 + 0..15 − 8 + 0..15`, e o lago tira mais 8 e ocupa 16 blocos (`MineFactoryReloadedWorldGen.java:84-87,92-99`; `WorldGenLakesMeta.java:21-23`): alcança de x−1 a x+1 [D por leitura] | **sem classe atribuída**: raio real [NV]; candidata a (c) até medir [D]. Fonte: descompilado do jar (`temaE/dec/mfr`), revisão |
| Aether, Atum, RunicDungeons, ThaumicHorizons, gadomancy, Ex Nihilo, bedrock do ThaumicTinkerer, ReactorCraft, ElectriCraft | dimensão ou gerador listado em E §8 ou §5 sem análise própria | **sem classe atribuída** [NV] |
| Mirai (DH) | não gera; **pede** geração e carrega vizinhos de propósito | cliente da porta |

Outros pontos de E:
- **Toda dimensão com `ChunkProvider` próprio guarda estado na instância**, inclusive a vanilla (E §8). Gerar terreno
  em paralelo no mesmo mundo pede um gerador por thread ou uma trava por provedor.
- **A fila em série deve valer por `IWorldGenerator`**, não por mod (E §9.2). O `generateWorld` do fork e o
  `interceptIWG` da DragonAPI já são um ponto por gerador. Exceção: a retrogeração da DragonAPI chama o gerador por fora
  deles, no `ChunkEvent.Load` (R5).
- **As correções que já existem tratam cascata, recursão e salvamento, não concorrência** (E §9): Hodgepodge,
  `ChunkGate`, PylonGuard, SaveRelief, salisarcana e chromatifixes.

---

## 7. Requisitos para a porta única do Degrau C (para não fechar a geração em paralelo)

Cada requisito traz o motivo e a evidência. "43x" indica o item da decisão 43 que depende dele.

**Mapa e estado**

- **R1. Um só ponto de publicação no mapa.**
  - Cobre as 3 entradas (`ChunkProviderServer.java:262`, `ChunkIOProvider.java:46`, `CraftWorld.java:301`) e a
    fachada `loadedChunkHashMap.add` (`VanillaChunkHashMap.java:52`). Nos bytes finais nenhum mod chama `add` na
    fachada (§2.1); cobrir a fachada é defesa, não caminho usado hoje (reflexão: [NV]).
  - Confere se a coordenada já está ocupada e chama `onChunkLoad`, o evento e os vizinhos uma vez.
  - Motivo: pôr um chunk por cima de outro troca o objeto em silêncio (§2.5 [V]). É também a base da 43a ("só entra
    quando fica pronto").
  - Se no Degrau C só conta ou também corrige: pergunta Q3.
- **R2. A porta sabe de toda saída do mapa** (`ChunkProviderServer.java:570`) e tem a lista de motivos de "pode
  descarregar?".
  - Motivo: na 43b nenhum chunk em construção, nem vizinho de quem está populando, pode sair do mapa.
  - A proteção que o Hodgepodge tem para isso **não está aplicada** aqui (A §5.1 [V]; B §2.9).
  - Se a porta **muda** a descarga já no Degrau C: pergunta Q4.
- **R3. Cobrir a etapa 2 da carga assíncrona, inclusive o ramo do chunk `null`** (`ChunkIOProvider.java:37-40`), que
  hoje chama `originalLoadChunk` por fora da guarda de `ChunkProviderServer.java:176`. Cobrir também os dois caminhos
  do `CraftWorld`.
  - Motivo: nenhum dos 7 pontos do Degrau B cobre esses caminhos (A §5b, §6.1 [V]; D-41).
- **R4. Registro por chunk com estado.**
  - O tipo deve aceitar os estados da 43 (pedido, lendo, gerando, populado, com luz, publicado, descarregando),
    mesmo que o Degrau C só use poucos.
  - Motivo: a 43b passa a ser regra sobre estados, sem trocar a interface (A §6.3-2; B §6 item 1).
  - Todo caminho de saída muda o estado, inclusive o cancelamento com a etapa 1 já rodando: aí o chunk lido é
    descartado sem etapa 2 e o registro tem de sair de "lendo" (`AsynchronousExecutor.java:181-183,206-215`).
  - Quantos estados: pergunta Q6.

**Geração**

- **R5. Ser o único chamador do gerador e da população.**
  - Gerador: `ChunkProviderServer.java:246`, `CraftWorld.java:242`.
  - População: `ChunkProviderServer.java:299`, `ChunkIOProvider.java:76`, `CraftWorld.java:305-319` e as chamadas do
    Hodgepodge.
  - Ter um "contexto de geração" em volta de `populate` + populadores + `generateWorld`.
  - Pôr também nesse contexto o `recreateStructures` (`ChunkProviderServer.java:367`, `ChunkIOProvider.java:52`).
    Motivo: ele roda os geradores de estrutura ao carregar chunk já gerado (D-33) e mexe no estado do
    `MapGenStructure`, que a 43c precisa proteger (A §6.1).
  - Manter o ponto **por `IWorldGenerator`**, onde a fila em série da 43e se pendura (E §9.2).
  - Mais um chamador de `IWorldGenerator.generate`, por fora de `generateWorld` e do `interceptIWG`: a retrogeração da
    DragonAPI, no `ChunkEvent.Load` (postado dentro de `onChunkLoad`, `Chunk.java:1034,1051`), para os geradores postos
    por `addRetroGenerator`, cuja lista vem da config (`RetroGenController.java:81-112`; `DynamicRetrogenSettings.java:59`,
    o único chamador: `grep -rl addRetroGenerator` nos bytes finais só acha as duas classes da DragonAPI). O `addHybridGenerator` registra um gerador normal (`:44-45`). Se a lista está vazia na cópia:
    [NV, depende de `config/`]. A porta precisa pôr esse caminho no contexto de geração, ou pelo menos contá-lo.
  - Deixar o tamanho da janela de escrita como **parâmetro**, não como número fixo no código (E §9.1).
  - Motivo: a 43c, a 43d e a 43e se penduram nesse contexto (A §6.3-3).
- **R6. Aceitar reentrada na mesma thread para outros chunks e registrá-la; tratar à parte o pedido aninhado da mesma
  coordenada.**
  - Motivo: a cascata de terreno é legítima hoje. O Hodgepodge só adia a população aninhada, e só depois que o tick
    começou (§2.4; A §3.4 [V]).
  - O detector do Moonrise (§4.1) não é regra contra carga dentro de carga: recusa agendar de dentro da seção crítica do
    agendador. Recusar a cascata aqui não dá: com `loadChunkOnRequest: true`, a carga aninhada é o caminho normal da
    população (A §3.4) [D quanto ao efeito de recusar].
  - **Pedido da mesma coordenada antes de o chunk entrar no mapa.** A etapa 2 roda `loadEntities` e
    `ChunkDataEvent.Load` antes de pôr o chunk no mapa (`ChunkIOProvider.java:43-46`). Se código de mod ali lê o mundo
    nesse chunk: `provideChunk` → `loadChunk` → carga síncrona → `skipQueue` roda as etapas de novo
    (`AsynchronousExecutor.java:338-346`; `:158-204`). Efeito: no caminho síncrono, 2 leituras do disco e 2 objetos,
    com as entidades dos dois no mundo (duplicação); no assíncrono, o mesmo chunk publicado 2 vezes, com `loadEntities`
    e `onChunkLoad` 2 vezes. O `originalLoadChunk` tem o mesmo furo: só avisa "already being loaded"
    (`ChunkProviderServer.java:225-229`). [V código; reproduzido em modelo (§10.3); no servidor: NV; se a Bellow (mixin
    em `loadEntities`) ou o NeoStates (`ChunkDataEvent.Load`) leem o mundo nesse ponto: NV.]
  - Regra para a porta: o pedido aninhado da mesma coordenada **não** roda a etapa 2 de novo e **não** espera o próprio
    estado ficar pronto (a thread principal esperaria a si mesma e o servidor travaria).
  - Opções, sem decisão aqui: (a) devolver ao pedido aninhado o objeto em construção; (b) recusar com erro e registrar
    com pilha; (c) no Degrau C só contar e registrar, como a Q3. Recomendação: tratar junto da Q3 (é o mesmo risco de
    duplicação): no mínimo contar e registrar no Degrau C; a escolha entre (a) e (b) vai para o plano, com teste de
    conservação de entidade.
- **R7. Medir o tempo por `IWorldGenerator` (inclusive o chamado pela retrogeração da DragonAPI, R5) e a cascata.**
  - Motivo: o D-29 pede limite de tempo por gerador (E §6.1), e o desenho da 43 precisa de dados de cascata que hoje
    não existem.
  - Também é preciso coordenar, ou pelo menos medir, os quatro orçamentos que já existem (§3.3).

**Threads**

- **R8. Pedido de qualquer thread, execução na thread dona do mapa** (hoje a principal), com prioridade e cancelamento,
  **com as 3 exceções que o Degrau B já teve de abrir**. Sem elas, o "pede e espera" trava:
  - O cancelamento deve funcionar como o `dropQueuedChunkLoad` de hoje.
  - (a) **Thread de E/S de chunks.** Na etapa 1 roda código de mod (§2.2). Se ela pedir um chunk pela porta e esperar a
    principal, e a principal tiver pedido esse mesmo chunk em modo síncrono, a principal está parada em `Task.initSync`
    esperando a etapa 1: as duas ficam presas (`AsynchronousExecutor.java:122-138`). O Degrau B deixa essa thread passar
    sem esperar (`FaseParalela.java:714-720`). [V código; reproduzido em modelo: as duas threads em WAITING, §10.3]
  - (b) **Thread de fora com o monitor do `SimplePluginManager`.** A principal, executando a carga, precisa desse
    monitor para o `ChunkLoadEvent` (`SimplePluginManager.java:482-496`; `ChunkProviderServer.java:281`;
    `ChunkIOProvider.java:58`): se a thread de fora esperar a principal, as duas ficam presas. O Degrau B abre exceção
    para ela (`docs/09-plano-degrau-b.md:144-148`; `FaseParalela.java:694-702`).
  - (c) **Parada.** Com `stopServer` rodando em outra thread porque a principal está presa (regra 5 da §7 do plano do
    Degrau B, `docs/09-plano-degrau-b.md:274-281`), um pedido de carga não pode esperar uma dona que não responde: a
    parada não acabaria e o mundo não seria salvo. Precisa de um caminho sem espera sem fim durante a parada.
  - Com a fase do Degrau B rodando, carga pedida por thread de região **continua proibida**: conta como violação, o
    padrão é parar o servidor (`ao_violar: parar`) e ela quebra invariantes da fase (versão do mapa de chunks, listas de
    tile e entidade) (`Guardas.java:66-67`; `FaseParalela.java:150`; `HoshiestarConfig.java:454-455`;
    `Invariantes.java:27-36`; `docs/09-plano-degrau-b.md:122,182`). A porta não transforma isso em caminho normal.
  - Motivo: hoje quem muda o mapa, a fila de tarefas da leitura e `loadingChunks` (`AsynchronousExecutor.java:220`) é
    quase sempre a principal, **mas não só ela**: uma thread de fora (tarefa assíncrona de plugin) carrega chunk sozinha
    depois do portão do Degrau B (`docs/09-plano-degrau-b.md:124`), e o fork não tem `AsyncCatcher.catchOp` (grep = 0).
    O Degrau B já delega (`Delegados.loadChunk/provideChunk`, `Delegados.java:424-446`) (A §6.3-4), mas como caminho de
    emergência: no teste 4 do Degrau B o contador de pedidos delegados ficou em 0 (`docs/10-relatorio-degrau-b.md:208`),
    então esse código não foi exercitado na carga real.
  - O mecanismo das exceções (passar direto, prazo, fila separada) fica para o plano do Degrau C, com revisão de
    concorrência; não está decidido aqui. Se algum mod ou plugin do modpack dispara (a) ou (b): [NV].
  - Isso entra em choque com `docs/02-arquitetura.md:265`: pergunta Q1.
- **R9. Ler o disco só por `AnvilChunkLoader.loadChunk__Async` e `chunkExists`.**
  - Motivo: é ali que o Hodgepodge devolve a versão "em voo". Ler a região direto traria o chunk **velho** (D §6.1-1 [V]).
- **R10. `chunkExists` chamado só na thread principal, ou corrigido no fork.**
  - Motivo: com o Hodgepodge, ele usa um objeto de coordenada único por mundo, gravado fora da trava (D §2.1 [V]).
  - Com duas threads, a resposta pode sair errada. Se a porta usar a resposta para decidir **gerar**, um "não existe"
    errado geraria por cima de um chunk salvo [D].
  - Ressalva [V código]: enquanto o `FIX_CHUNK_LOAD_DURING_SAVE` estiver ativo, o inject do Hodgepodge no começo de
    `chunkExists` usa um objeto **novo** e confere, sob a trava, a lista de pendentes e a de "em voo"
    (`MixinAnvilChunkLoader_LoadDuringSave.java:80-91,102-107`); depois disso o arquivo de região é lido pelos números
    x e z, não pelo objeto dividido (`AnvilChunkLoader.java:59-80`; o objeto dividido vem de
    `MixinAnvilChunkLoader_FixAllocations.java:22-27`). A corrida no objeto dividido tende a dar um "existe" errado,
    não um "não existe". Com essa opção ligada, o cenário "gerar por cima de um chunk salvo" quase não acontece; o
    "existe" errado continua possível [D].
- **R11. Callbacks de carga na thread principal**, como hoje (`finishActive`) (B §6 item 5).

**Ganchos de mods (formas de código que não podem mudar)**

- **R12. `ChunkDataEvent.Load` uma vez, na thread principal, antes de `onChunkLoad`; e `onChunkLoad` uma vez.**
  - Motivo: sem o evento, a água do NeoStates some na próxima gravação. Sem `onChunkLoad`, a camada funda da Bellow não
    é gerada (D §6.1-2,3 [V]).
  - Postar o evento duas vezes: efeito [NV].
- **R13. Nenhum código do fork dentro de `readChunkFromNBT`/`writeChunkToNBT`.**
  - Motivo: o ChunkAPI cancela no HEAD sem condição, então esse código nunca rodaria (D §2.3; conferido na consolidação [V]).
- **R14. Manter a forma de `originalLoadChunk`:**
  - o final `aload_3; areturn`;
  - um só `ChunkGenerationEvent.fire`;
  - nenhum `ASTORE` novo nessa variável depois da geração;
  - a chamada `Chunk.populateChunk` dentro do método.

  Manter também, por inteiro:
  - `populate(IChunkProvider,int,int)`;
  - `PlayerManager.updatePlayerPertinentChunks` e a chamada a `provideChunk` dentro dele;
  - o começo e o fim de `GameRegistry.generateWorld`;
  - `Chunk.populateChunk` e `onChunkLoad`;
  - em `AnvilChunkLoader`: `writeNextIO`, `addChunkToPending`, `writeChunkNBTTags`, `loadChunk__Async`, `chunkExists`;
  - `RegionFile.getChunkDataOutputStream`.

  Motivo: DragonAPI, o reparo Akashic, Hodgepodge, PlayerChunkAsync, CoFH, Bellow, EtFuturum e ChunkAPI casam essas
  formas. Se quebrar, o boot cai com erro fatal ou o mod desliga em silêncio (A §6.2; B §5; D §6.1-5 [V]). Qual dos
  dois acontece em cada caso: [NV].
  Consequência: o patch **envolve esses métodos por fora** e chama uma classe `hoshiestar.*` (A §7 P1, opção A).
- **R15. Manter os nomes e o efeito de `loadChunk(II)` (`func_73158_c`) e `provideChunk(II)` (`func_73154_d`).**
  - Motivo: DimDoors-Chunk-Gate chama por reflexão; Mirai, Bellow, PlayerChunkAsync e ftbchunks (via
    `ForgeChunkManager`) chamam direto (D §6.1-6 [V]).
- **R16. Ficar por baixo do `ChunkGenScheduler` do Hodgepodge e do PlayerChunkAsync, não no lugar deles.**
  - Motivo: o PlayerChunkAsync usa `require=0` e some em silêncio se o corpo do Hodgepodge mudar (D §5 [V]).

**Luz e regras do projeto**

- **R17. Luz intocada no Degrau C.**
  - Manter `func_150809_p`, `isLightPopulated` e `generateSkylightMap`; não ligar `use-async-lighting`.
  - O registro de estado (R4) deve prever "com luz" como etapa futura (C §9 opção A; A §7 P4).
- **R18. Regras do projeto:**
  - patch no fork com `// Hoshiestar`, nenhum Mixin nosso (decisão 23);
  - interruptor em `hoshiestar.yml`, e desligado = comportamento original;
  - convivência com as guardas do Degrau B (`ChunkProviderServer.java:176,311`, `Delegados`, o observador em `:264`,
    o cache `chunkmap`);
  - nada de `VarHandle` nem de outra API acima do Java 8 enquanto o bytecode for 52 (decisão 57; C §2).
  - Código de concorrência revisado por outro agente.

---

## 8. Ordem proposta depois do 1.0 e o que precisa de decisão

As perguntas repetidas foram juntadas: P3 de A, a pergunta 2 de B e Q3 de D são a mesma (Q5 abaixo).

### 8.1 Perguntas que precisam de resposta antes do plano do Degrau C

| # | Pergunta | Opções | Recomendação | Fonte |
|---|---|---|---|---|
| **Q1** | **Quem executa a carga na porta?** `docs/02-arquitetura.md:265` diz que a região usa a porta "sem esperar a thread global". O estudo mostra ganchos que só aguentam a principal: `chunkExists` com objeto único (R10), a fila do NeoStates sem trava, que o `ChunkEvent.Load` enche, os estáticos da Bellow, o agendador e o contexto de spawn do Hodgepodge | (a) a principal executa tudo que mexe no mundo, com as 3 exceções do R8 (thread de E/S de chunks, monitor do gerenciador de plugins, parada); com a fase rodando, carga pedida por região continua proibida (violação; o Degrau B só a delega como emergência, e no teste 4 nenhum pedido foi delegado); a leitura do disco continua na thread de E/S, como hoje; (b) a região executa a carga sozinha, o que exige consertar no fork cada gancho acima | **(a)** no Degrau C. Reabrir (b) só com a 43. A frase da arquitetura passa a dizer "pede sem travar a região; executa na dona do mapa". É difícil de desfazer só se o código do C assumir (a) por todo lado; R8 evita isso | A §6.3-4; B §3; D §3.2, §6.1 |
| Q2 | Onde a porta mora | (A) nos métodos atuais, chamando `hoshiestar.*`; (B) classe nova no lugar do corpo de `originalLoadChunk`/`populate` | (A): a (B) quebra a DragonAPI e o Hodgepodge (R14) | A §7 P1 |
| Q3 | Chunk duplicado ou trocado (§2.5): contar ou corrigir no Degrau C | contar e registrar; corrigir | contar com o interruptor ligado; corrigir com teste próprio de conservação de bloco e entidade. Mexe com a regra 3. Inclui o pedido aninhado da mesma coordenada (R6), que também duplica entidades | A §7 P2 |
| Q4 | A porta **muda** a descarga no Degrau C? A diz que a porta deve ser dona da descarga; a decisão 54 diz "só carga"; B dá risco alto à descarga em etapas | (a) no C só registra o estado e os motivos de "pode descarregar?", sem mudar o fluxo; (b) já assume a descarga em 3 etapas | (a): atende a R2 sem o risco alto; (b) com a 43 | A §6.3-5; B §6 item 3; decisão 54 |
| Q5 | Agendador do Hodgepodge: conviver ou substituir | conviver (a porta fica embaixo); substituir mais tarde e desligar o throttle por config | conviver no C e no 1.0. Desligar mexe em `config/` de produção, o que é decisão do admin | A P3, B pergunta 2, D Q3 |
| Q6 | Quantos estados no registro por chunk (A lista 9; B sugere 3) | 3 agora; o tipo completo agora com uso parcial | o tipo com os estados de A, e o Degrau C só usa carregando, pronto e descarregando. É fácil de mudar | A §6.3-2; B §6 item 1 |
| Q7 | Copiar código do Moonrise ou reescrever a ideia | copiar e adaptar (GPL-3.0-only, avisos); reescrever com crédito | reescrever: é Java 25, `VarHandle` e Minecraft 26.3 | B §7 |
| Q8 | Luz | A agora e B depois do 1.0; ou o admin testa o Supernova antes | A agora, B no plano da 43 | C §9 |

### 8.2 Para o admin, fora do Degrau C

- **Gravação que falha (§2.6, risco de bloco).** Candidato a patch no fork, convivendo com os 3 mixins do Hodgepodge.
  A primeira ideia ("se a escrita falhar, devolver o chunk à lista de pendentes") tem dois defeitos [D: provado por
  leitura do código, não reproduzido]:
  - **Versão velha por cima da nova.** A File IO Thread tira o chunk X (v1) da lista e a escrita falha; no meio, a
    principal salva X de novo (v2). Devolver v1 por `addChunkToPending` acha a coordenada e troca v2 por v1
    (`AnvilChunkLoader.java:228-249`). O chunk volta no tempo em relação aos vizinhos (item duplicado ou perdido).
  - **Falha permanente** (disco cheio). `writeNextIO` passaria a devolver sempre `true`; o laço `while (writeNextIO())`
    de `saveExtraData` (`AnvilChunkLoader.java:295-301`, chamado na principal por `WorldServer.java:1141`) nunca termina,
    e o `waitForFinish` também não (`ThreadedFileIOBase.java:29-40,74-84`): a parada não acaba.
  - Regras que o patch precisa cumprir: a gravação mais nova sempre ganha (nunca trocar uma versão pendente mais nova
    pela que falhou); falha permanente não pode prender `saveExtraData` nem a parada. O Moonrise não reenfileira:
    guarda o dado que falhou para leitura, e a gravação mais nova sempre ganha (`MoonriseRegionFileIO.java:1304-1345`).
  - O mecanismo (guardar só para leitura, como o Moonrise; reenfileirar conferindo a versão e com limite de tentativas;
    ou outro) fica para o desenho do patch, com revisão de concorrência.
  - Pergunta: entra como correção do 1.0, com desenho e teste próprios, ou fica depois?
  - Recomendação: correção do 1.0, porque é segurança do mundo (regra 3). O custo deixa de ser o "baixo" de B §6
    item 14: com as duas regras, é médio [D].
- **SaveRelief × Hodgepodge (§3.4).** Recomendação: o admin corrige o caminho na SaveRelief.
- **Conferir valores em `config/`.** A pasta é proibida para os agentes. Valores a olhar: `throttleChunkGeneration`,
  `chunkGenBudgetMs`, `fixChunkLoadDuringSave`, `fixChunkSaveQueueRace`, `threadedWorldDataSaving`,
  `fixGetBlockLightValue`, `useLighterWater`, as opções da Bellow e as do NeoStates.
- **Política em erro de geração** (B §6 item 17): seguir ou derrubar o servidor.

### 8.3 Perguntas para a geração em paralelo (depois do 1.0)

| # | Pergunta | Recomendação de quem estudou | Fonte |
|---|---|---|---|
| P-A | Janela de escrita: 3×3, como diz a 43(d), ou 4×4 | 4×4, como parâmetro (E). A 43(d) foi escrita como proposta, então mudar é decisão do admin | E §9.1; decisão 43 |
| P-B | Terreno: trava por provedor (paralelo entre dimensões) ou um provedor por thread | trava por provedor primeiro, e só depois de consertar o `IntCache` (§6.1 +3), que é um só para a JVM e a trava por provedor não cobre; provedor por thread só nos conferidos | E §9.3; revisão |
| P-C | Aceitar que a semente dê outro resultado em chunk **novo** de mods com módulo (`world.rand` trocado, +8 somado). Os chunks já gerados não mudam | pergunta aberta; difícil de desfazer para os chunks gerados no meio-tempo | E §9.4 |
| P-D | População: em série na principal (D, por dedução, pelo contexto de spawn por mundo) ou paralela para a classe (a) depois dos consertos (E) | não há conflito real: em série **até** os consertos do §6.1 (inclusive o contexto de spawn); a classe (a) só depois. Marcado como dedução | D §6.2; E §3, §5 |
| P-E | Reentrada do `BiomeDecorator`: corrigir quando | primeiro o teste que mostre a decoração fora do lugar, na etapa da geração | A §7 P5 |
| P-F | Módulos em mods de licença fechada (Reika: "all rights reserved") | perguntar ao admin antes; não copiar código | E §10 |
| P-G | Contador de recursão do Hodgepodge e `WeakHashMap` do NeoStates nas próximas ondas do Degrau B | sonda primeiro (hoje é hipótese) | D §9 Q2 |

### 8.4 Ordem proposta

Os itens 0 a 2 vêm **antes** do 1.0 (Degrau C); a partir do 3, **depois do 1.0** (issue #11).

Esta ordem é **minha dedução** a partir das entradas, não está escrita em nenhuma delas.

0. **Passo 0 do Degrau C (decisão 57), antes de tudo:** conferir se as classes `hoshiestar.*` podem ir para bytecode 65.
   Fica fora deste estudo. Achados laterais que servem ao passo 0:
   - o lwjgl3ify registra no log as listas de exclusão do `LaunchClassLoader` (`Lwjgl3ify.java:60-85`; linha
     "LaunchClassLoader transformer exclusion: com.mitchej123.hodgepodge.core..." no `console.log`). É o mesmo mecanismo
     do caminho (b) (B §8; D §10 [V]);
   - o Mirai tem nomes `jvmdowngrader$` em bytecode 52, o que sugere que foi rebaixado por uma ferramenta (D §10; a
     ferramenta é [NV]);
   - o UniMixins roda o Mixin 0.8.7 com compatibilidade `JAVA_8` (D §10 [V]);
   - o `VarHandle` do `SWMRNibbleArray` do Moonrise só entra se o 65 passar (C §2).
1. **Degrau C** (porta única, R1 a R18) e, se o admin aprovar, o patch da gravação que falha.
2. **Medir com a porta:** caminhos de chunk duplicado, cascata e tempo por `IWorldGenerator` (R7), com a carga sintética.
3. **Consertos globais do §6.1**, começando pelos estáticos que valem para todos os mundos (`IntCache`,
   `BiomeDecorator`, `fallInstantly`, peças de stronghold e fortaleza, `GenLayer` estática do Galacticraft).
   - O `IntCache` tem de estar consertado **antes** do item 4: duas dimensões gerando terreno ao mesmo tempo dividem os
     vetores dele (§6.1 +3).
   - Motivo [D]: mesmo o "paralelo só entre dimensões" do P-B divide esses estáticos.
   - [D] As peças de stronghold são montadas pelos `MapGen` que rodam dentro de `provideChunk`, na etapa de **terreno**
     (`ChunkProviderGenerate.java:220-229`, A §3.1). Por isso o estado estático delas já pesa no terreno em paralelo;
     falta conferir em que chamada exata a lista estática é usada [NV].
4. **Terreno em paralelo entre dimensões** (trava por provedor), com o chunk fora do mapa até ficar pronto (43a) e os
   estados (43b).
5. **Janela de escrita (43d) e fila em série por `IWorldGenerator` (43e).** A classe (c) fica em série; a classe (b)
   ganha módulos um a um.
6. **Luz, opção B** (BFS no corpo de 6 argumentos, fila por thread, luz como etapa).
7. **Provedor por thread** nos provedores conferidos; classe (a) em paralelo.

Nada disso tem medição nova: o peso esperado vem do §2.7 (picos de exploração e pré-geração, não o tick normal).

---

## 9. Licenças

| Código | Licença (arquivo conferido pela entrada) | O que exige se o **código** entrar | Se só a **ideia** entrar |
|---|---|---|---|
| Crucible (fork) | GPL-3.0 (`/srv/hoshie/work/Crucible/LICENSE`); "only" ou "ou posterior": [NV] | o servidor derivado segue GPL-3.0 | — |
| FML | LGPL-2.1 ou posterior | mudanças nesses arquivos ficam LGPL | — |
| Minecraft Forge | Minecraft Forge Public Licence 1.0 (texto não analisado em detalhe) | ler antes de copiar para fora do fork | — |
| Código Mojang | não é livre | só patch, como o fork já faz | — |
| Moonrise, leafpile | **GPL-3.0-only** (`fabric.mod.json:22`; `build-logic/src/main/kotlin/leafpile.publishing.gradle.kts:8`, `gpl3OnlyLicense()`, e o `LICENSE` do clone é a GPL versão 3, conferidos na revisão) | ao **distribuir**: aviso de modificação com data, aviso de licença, o todo em GPL-3.0 versão 3; rodar no próprio servidor sem entregar cópia não é distribuir (`LICENSE.md:104-107`) | sem obrigação legal; crédito é boa prática |
| Starlight, Supernova | LGPL-3.0 | manter o aviso, marcar o que mudou, entregar o fonte; combina com GPL-3.0 | idem |
| Lumi, ChunkAPI | LGPL-3.0-only | idem, sem "versão posterior" | idem |
| Hodgepodge, GTNHLib, lwjgl3ify | LGPL-3.0 | idem | idem |
| CoreTweaks | MIT (código próprio); Apache-2.0 nas bibliotecas embutidas | manter o aviso e o `NOTICE` | — |
| UniMixins | Unlicense, com módulos LGPLv3/LGPLv2.1; MixinExtras MIT | conforme o módulo | — |
| GeckoLib, chromatifixes, CustomNPC+ | MIT | manter o aviso | — |
| salisarcana | GPL-3.0 com LGPL | mesma licença | — |
| IndustrialUpgrade | AGPL-3.0 | contaminaria o servidor inteiro: evitar | — |
| BuildCraft | Minecraft Mod Public License (termos [NV]) | não copiar sem ler | — |
| DragonAPI, ChromatiCraft, RotaryCraft (Reika) | "All rights reserved"; distribuição só com permissão | **não copiar**; correção embutida que muda os bytes na carga: conferir com o admin [NV jurídico] | — |
| Mods do admin (Akashic-*, Bellow, NeoStates, ATM-Family), ftbchunks, Mirai e os demais geradores | sem arquivo de licença no jar [NV] | perguntar ao admin antes de copiar | — |

Tudo isto é leitura do texto das licenças pelos agentes, **não parecer jurídico**. Nenhum código de terceiros foi
copiado para este relatório.

---

## 10. Divergências, não verificado e fontes

### 10.1 Divergências entre as entradas

| Ponto | O que cada uma diz | Escolha e motivo |
|---|---|---|
| `server.jar` do `srv52` × `base-68` | A: "mesmo tamanho (1.888.621), não comparado byte a byte"; D: os dois diferem (`7b531764…` × `e325233e…`) | **Conteúdo igual.** Conferido na consolidação: mesmo tamanho (11.888.621 bytes; o número de A perdeu um dígito), mesma lista de entradas e **0 entradas com conteúdo diferente** (SHA-256 de cada entrada). O SHA do jar difere só pelo invólucro do zip (provavelmente data dos arquivos; causa [NV]). O que entra nos transformadores é igual nas duas cópias; o resultado ainda depende de `config/`, que não foi comparado (§10.2) |
| Pool da carga assíncrona | A: `max(1, teto(jogadores/50))`; B: "1 thread base e +1 a cada 50" | **A.** Conferido em `ChunkIOExecutor.adjustPoolSize` |
| ChunkAPI cancela sempre o código vanilla? | D: sim [V]; C: [NV] | **Sim.** No fonte da tag 0.8.4 (`a05638f6`), os dois injects no HEAD terminam em `ci.cancel()`/`cir.setReturnValue` sem condição, e o gancho está nos bytes finais. A igualdade entre o jar e a tag é pela versão, não byte a byte |
| Custo da luz | A: 1,34% total, 0,56 fora da população; C: 1,33% | **A.** 1,33% é só `updateLightByType`; 1,34% é a união revisada (`perfil-producao.md:230` × `:330`). Fora da população vale 0,56, não o "~1,1" da primeira versão do perfil |
| Número de jars | K e D: 235; C e o pedido: 237 | **235 jars** + 2 pastas vazias (`1.7.10/`, `ic2/`) = 237 entradas em `mods/` (conferido com `ls`) |
| `BlockSand` × `BlockFalling` `fallInstantly` | A e B citam as mesmas linhas com nomes diferentes | **Uma flag só**: `BlockSand extends BlockFalling` e não redeclara o campo (conferido) |
| Proteção de descarga do Hodgepodge age? | B: "provavelmente não, NV em execução" | **Não está aplicada:** o mixin está ausente dos bytes finais (A §5.1 [V]) |
| Hodgepodge e PlayerChunkAsync no mesmo método | B: "se aplicam juntos: NV" | **Aplicam juntos**, Hodgepodge antes (D §5, bytes finais [V]) |
| Raio da fila de luz do Moonrise | B: NV | **Usa a fila por área com o raio da etapa LIGHT** (C §5, `StarLightInterface.java:894-897` [V]) |
| Como o DistantHorizons gera | B: NV | **Pede `loadChunk` do 3×3 na principal, no fim do tick** (D §2.5 [V]) |
| Fossils: onde carrega o chunk fixo | E linha 133: "em todo chunk gerado nessas dimensões" | **Em toda dimensão onde o gerador roda.** A carga vem antes da conferência da dimensão (`WorldGenMiscStructures.java:86,105`; `javap` offsets 717-730). Conferido na revisão |
| Ordem dos donos em `originalLoadChunk` | D §5: DragonAPI → Hodgepodge → observador | **DragonAPI → observador → Hodgepodge** (`javap -p -c`, offsets 165, 307, 495). Conferido na revisão |
| Hodgepodge e a cascata | primeira versão deste relatório: "corta a cascata" | **Só adia a população aninhada, e só depois que o tick começou** (`MixinChunkProviderServer_DeferPopulation.java:35`) |
| Detector de recursão do Moonrise | primeira versão deste relatório: "recusa agendar carga de dentro de uma carga" (B §6 item 4 diz "detecta e registra em vez de travar", para a porta) | **Recusa agendar com a trava de agendamento ou de ticket da área na mão** (`ChunkTaskScheduler.java:366-372`) |
| `IntCache` | A §3.3: o Hodgepodge reescreve o corpo; primeira versão: `synchronized` "funciona" | **Corpo vanilla nos bytes finais** (0 referências a `FastIntCache`; `fastIntCache` tem padrão `false`), e o `synchronized` não isola as threads (§6.1 +3) |
| Número de consertos globais | E: 7 | **Pelo menos 10** (§6.1): faltavam o contexto de spawn do Hodgepodge (D), stronghold/fortaleza (B) e `IntCache`/`GameRegistry` (A) |
| Janela de escrita | 43(d), B e Bellow: 3×3; E: 4×4 | **Não escolhida:** pergunta P-A ao admin, com a recomendação de E |
| Estados do registro | A: 9; B: 3 | **Não escolhida:** pergunta Q6, com recomendação |
| Descarga no Degrau C | A: porta dona da descarga; decisão 54: só carga | **Não escolhida:** pergunta Q4, com recomendação |
| População em série × paralela | D: em série; E: classe (a) em paralelo | compatíveis: em série até os consertos; ver P-D |
| Porta e região | `docs/02-arquitetura.md:265`: região sem esperar a global; A, B e D mostram ganchos que só aguentam a principal | **Não escolhida:** pergunta Q1 |

### 10.2 Não verificado (consolidado)

**Configuração e ambiente**
- Valores efetivos em `config/` da cópia e da produção (lista no §8.2). Só os padrões no código e a presença do mixin
  nos bytes finais foram vistos.
- O dump é do boot `srv52`. O `server.jar` e os mods são iguais aos da `base-68` (§10.1). Já a igualdade de `config/`
  entre `srv52`, `base-68` e produção não foi comparada, e é ela que liga e desliga mixins.
- Os três jars `-javaagent` na raiz da cópia; os transformadores do lwjgl3ify no nível do RFB.

**Risco de bloco (efeito, não código)**
- Os cenários de chunk duplicado ou trocado em execução; quem no modpack chama `loadChunk(x,z,false)` ou
  `regenerateChunk`; chamadas a `loadedChunkHashMap.add` por reflexão ou em classes que não carregaram no boot (pelo
  nome SRG, nos bytes finais, nenhuma; §2.1).
- Se algum mod ou plugin do modpack dispara os travamentos (a) e (b) do R8; se algum mod lê o mundo no chunk em carga
  dentro da etapa 2 (Bellow em `loadEntities`, NeoStates no `ChunkDataEvent.Load`), o gatilho do pedido aninhado do R6.
- O efeito do `IntCache` dividido num servidor real (só reproduzido em modelo) e o valor de `fastIntCache` em `config/`.
- Se a gravação que falha perde o dado de fato em execução; se algum mod fora do Hodgepodge (por exemplo a SaveRelief)
  guarda essa gravação.
- A corrida do `chunkExists` com duas threads; o contador de recursão do Hodgepodge; o `WeakHashMap` do NeoStates.
- O efeito de postar `ChunkDataEvent.Load` duas vezes no NeoStates.
- Se a reentrada do `BiomeDecorator` desloca decorações.

**Ganchos de mods**
- O que fazem por dentro: `doLightUpdate` e os ganchos de população da DragonAPI; `DeepGen`/`LegacyGeneration`,
  `DeepStages.advance`, `DeepDecorator.tryAround` e `DeepTerrain` da Bellow; ChunkAPI-Bridge; ChromatiFixes;
  TickRelief; PlayerChunkAsync (detalhe); o akashicmixer.
- Se as injeções do R14 usam `require` estrito (o boot cai) ou não (o efeito some).
- Por que o `EntityGuard_Bukkit` do Hodgepodge não aplica (D-71).
- Ganchos em `updateLightByType`/`computeLightValue` além dos conferidos.
- Edições ASM que não deixam nome nem chamada nova (WorldGen-Frame-Fix, o reparo DragonAPI, ATs, transformadores dos
  Akashic lidos em lote).
- A lista de mixins do Hodgepodge sobre carga e descarga que não foi aberta (`PREVENT_LOADING_CHUNKS_*` em detalhe,
  `FIX_CHUNK_LOADING_FROM_BLOCK_UPDATES`). A busca por mixins de geração foi só pelo nome.
- Pacotes do ChunkAPI nas threads do Netty; o lado do observador de pasta da GeckoLib; em que thread o DimDoors chama
  `ChunkGate.ensureLoaded`; o padrão de `BACKPORT_SERVER_TICKING` da GTNHLib.

**Geradores**
- O tamanho real das estruturas por schematic (Fossils, Witchery, OreSpawn, portais do DimDoors, torre do Wizardry,
  EtFuturum, frutíferas do Pam's).
- O valor de `generateMoai` do Fossils (liga a carga dos chunks fixos em toda dimensão).
- O raio real da árvore de borracha gigante do MineFactoryReloaded e se a classe dela nos bytes finais é igual à do jar.
- Se a lista de geradores de retrogeração da DragonAPI (`DynamicRetrogenSettings`) está vazia na cópia.
- Se os componentes das estruturas do Twilight e do Galacticraft escrevem só na caixa do chunk.
- ReactorCraft, ElectriCraft, ExtraPlanets e EtFuturum em detalhe.
- A lista completa de ouvintes de `PopulateChunkEvent`, `DecorateBiomeEvent` e `OreGenEvent`.
- Se o cache de biomas aguenta leitura em paralelo depois de um módulo.
- Se o laço do D-29 é infinito ou só longo.
- Se a ordem do `HashSet` de geradores muda o mundo entre boots.
- Só 17 classes geradoras foram conferidas nos bytes finais.

**Luz**
- Quantas das 224 + 43 classes com luz por posição leem tile entity.
- Supernova no Crucible (boot, Bukkit, índice de variável local, convivência com a Bellow e com o Degrau B, chaves no
  modo escalar).
- Se tiles já liberados no Degrau B chamam a luz direto de uma thread de região (M15).
- Busca da M16 só por nome, só em `mods/`, sem reflexão.
- O resto de `SkyStarLightEngine.lightChunk`; quem chama `runLightUpdates` no vanilla 1.20; quem chama `relightBlock`
  no `setBlock` do chunk.

**Moonrise**
- `ThreadedTicketLevelPropagator`, `obtainGroup0`, o caminho de leitura e descompressão, a ordem de parada.
- Se a gravação que falhou é regravada sozinha.
- As classes da Mojang (`ChunkPyramid`, `ChunkStep`, `ChunkLevel`, `WorldGenRegion`).
- As diferenças entre o Moonrise 26.3 e a versão usada pelo Folia estudado antes.

**Licenças**
- Se a licença do fork é "only" ou "ou posterior".
- O texto da Minecraft Forge Public Licence e da Minecraft Mod Public License.
- A licença dos jars sem arquivo de licença (mods do admin, ftbchunks, Mirai, a maioria dos geradores).
- A parte jurídica das correções em memória de mods Reika.
- Nada disto é parecer jurídico.

**Medição:** nenhuma nova. Todos os números vêm de `docs/pesquisa/perfil-producao.md` e `DIAGNOSTICO.md`.

### 10.3 Fontes

**Entradas** (em `/srv/hoshie/investiga/`): `estudo2-pipeline.md` (A), `estudo2-moonrise.md` (B),
`estudo2-starlight.md` (C), `estudo2-bibliotecas.md` (D), `estudo2-geradores.md` (E), `estudo2-coleta.md` (K).
Os scripts de cada uma ficam onde a entrada diz (por exemplo `/srv/hoshie/investiga/estudo2-jars/temaD/scripts/`,
`/srv/hoshie/investiga/scripts/estudo2-luz/`, `/srv/hoshie/investiga/scripts/estudo2-geradores/`).

**Código de terceiros clonado** (em `/srv/hoshie/investiga/fontes/`):

| Projeto | Versão | Commit |
|---|---|---|
| Moonrise | branch `mc/26.3` | `c974e16ea4e12b20de31f429be3945d8896aa7ae` |
| leafpile | `v1.3.3` | `468be4b9f99fa1280bb2590fd59a51aa247ba1cc` |
| Starlight | branch `fabric` (1.20.4) | `cca03d62da48e876ac79196bad16864e8a96bbeb` |
| Supernova (fork GTNewHorizons) | — | `f448da1aaf8f9f786405b586fb9934cdabf6c273` |
| Lumi | — | `9bcb6160eb095bef49acbd6c6584d2ad9028d46d` |
| Hodgepodge | `2.8.10` | `6db5fa7f17b44ad7ac503180a291dcbb4a836ea2` |
| ChunkAPI | `0.8.4` | `a05638f671b386d7464fd9f922745e7985cb109b` |
| GTNHLib | `0.12.11` | `d94fce85bdf1e6a0b0b8c50b08ac5ab263ae957e` |
| CoreTweaks | `0.3.4.7-GTNH` | `71f2329a6fed5eea29fce4241b82e1751e6b30e4` |
| lwjgl3ify | `3.0.31` | `f9ad600cf90f54a0b3a4c13e78bce8162e77c9bc` |
| UniMixins | `0.3.1` | `c47090bcae511563f2999ddff3317edc6f23364d` |

**Fork:** `/srv/hoshie/work/Crucible`, ramo `hoshiestar`, commit `ef3cc2f6`.

**Bytes finais:** `/srv/hoshie/investiga/java21/srv52/RFB_CLASS_DUMP/Launch`.

**Jars:** cópias fora de `mods/`, com SHA-256 em `/srv/hoshie/investiga/estudo2-jars/temaD/sha256.txt` e
`.../temaE/sha256.txt`.

**Projeto** (só trechos):
- `PROGRESSO.md`, decisões 23, 43, 44, 51, 54 e 57 (linhas 111, 134, 135, 144, 147, 150);
- `DIAGNOSTICO.md` (D-03, D-10, D-17, D-29, D-33, D-41, D-53, D-67, D-71, D-76, D-78, pelas entradas);
- `docs/pesquisa/perfil-producao.md:222-236,320-332`;
- `docs/02-arquitetura.md:262-290`.

**Conferido na consolidação** (comandos rodados para este relatório):
- `ls /srv/hoshie/base-68/mods | wc -l` → 237; `ls .../mods/*.jar | wc -l` → 235; pastas `1.7.10/` e `ic2/`.
- `sha256sum` e `stat` dos dois `server.jar` → `7b531764…` × `e325233e…`, os dois com 11.888.621 bytes. Script
  Python (`zipfile`) comparando o SHA-256 de cada entrada → mesma lista, "entradas diferentes: 0".
- `sed -n 1,40p .../chunkio/ChunkIOExecutor.java` → `adjustPoolSize`: `Math.max(BASE_THREADS, ceil(players / 50))`.
- `sed -n 55,110p` do `AnvilChunkLoaderMixin.java` do ChunkAPI (tag 0.8.4) → `require = 1`, `cancellable = true`,
  `ci.cancel()` e `cir.setReturnValue(chunk)` sem condição.
- `sed` em `ChunkProviderServer.java:432-461` e `grep` em `BlockSand.java`/`BlockFalling.java` →
  `BlockSand extends BlockFalling`; o campo só existe em `BlockFalling.java:12`.
- `sed` em `perfil-producao.md:222-236,320-332` → 1,33% (`updateLightByType`) × 1,34% (união revisada).

**Conferido na revisão** (correção deste relatório a partir dos achados do `revisor` e do `revisor-concorrencia`):
- `javap -c -p` do `WorldGenMiscStructures` nos bytes finais → offsets 114-117 (`generateMoai`, `ifeq 938`), 719
  (`func_72938_d`) e 722 antes de 730 (`field_76574_g`); `Revival.java:123-138` no descompilado.
- `grep -c -i minefactory estudo2-geradores.md` → 0; `javap -c -p` de `MineFactoryReloadedCore` (cópia do jar em
  `temaE/jars`) → offset 107 `WorldHandler.registerFeature`; leitura de `temaE/dec/mfr`.
- Leitura de `RetroGenController.java:39-45,81-112`, `DynamicRetrogenSettings.java:55-62` e `Chunk.java:1034,1051`.
- `javap -p -c` do `ChunkProviderServer` nos bytes finais → offsets 165, 307 e 495.
- `sed` em `MixinChunkProviderServer_DeferPopulation.java` (tag 2.8.10) → linha 35.
- `sed` em `ChunkTaskScheduler.java:355-380` (Moonrise `c974e16`) e em `AreaDependentQueue.java:202-216,335-381`
  (leafpile `468be4b`).
- `sed` em `MixinAnvilChunkLoader_LoadDuringSave.java:55-108`, `MixinAnvilChunkLoader_FixAllocations.java` e
  `AnvilChunkLoader.java:55-82,228-302` do fork; `ThreadedFileIOBase.java:25-86`; `MoonriseRegionFileIO.java:1300-1348`.
- `grep -rl field_73244_f` nos bytes finais, fora e dentro de `net/minecraft`, e `javap -c -p` das 6 classes de mod
  inteiras → nenhuma chamada a `func_76163_a`/`func_76159_d`.
- `javap -p` e `javap -c -p` do `IntCache` nos bytes finais → métodos `synchronized`, 0 referências a `FastIntCache`;
  `SpeedupsConfig.java:73-76` (padrão `false`).
- `grep -rn 'AsyncCatcher.catchOp'` no fork → 0; leitura de `FaseParalela.java:690-722`, `AsynchronousExecutor.java:118-216,335-348`,
  `SimplePluginManager.java:480-497`, `docs/09-plano-degrau-b.md:120-126,142-149,180-183,274-281`, `Guardas.java:60-70`,
  `HoshiestarConfig.java:450-456`, `Invariantes.java:25-37`, `Delegados.java:420-446`, `docs/10-relatorio-degrau-b.md:208`.
- `build-logic/src/main/kotlin/leafpile.library.gradle.kts:29-31` (`target(25)`) e `leafpile.publishing.gradle.kts:8`.
- **Programas de teste em modelo** (escritos pelo revisor-concorrencia; cópia guardada em
  `/srv/hoshie/investiga/harness-revisao-12/`, a pasta original era temporária). As cópias de `AsynchronousExecutor` e
  `IntCache` dentro deles são iguais às do fork (`diff` sem diferença). Saída na minha execução (`java -cp out <classe>`):
  - `HPortaR8`: "FALHOU: travou. Server thread: WAITING em Object.wait; Chunk I/O Executor Thread-1: WAITING";
  - `HReentra`: "caso 1 (sincrono): etapa1=2 etapa2=2 publicacoes=2 objetos distintos=2; caso 2 (assincrono): etapa1=1
    etapa2=2 publicacoes=2 objetos distintos=1";
  - `HIntCache`: "mesmo vetor entregue as duas threads: true; A gravou 7 e agora le 99".
  São modelos fora do servidor: provam o mecanismo, não que o modpack o dispare.
