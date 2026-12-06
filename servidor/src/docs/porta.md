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
`pilhas` e `quem`: "ainda não implementado (passo 5)"; `modo`: passo 6; `injetar`: passo 2.

## 5. Testes

`src/test/porta/teste-porta.bash` (roda no `servidor/test.sh`): leitor das listas; chaves no yml (padrões, arquivo válido,
inválido); cada recusa com listas revisadas injetadas; raio 1, 3, 4 e `mundo` no mapa, dos dois lados de cada limite; dois mundos com
raios diferentes no mesmo cálculo; suspensão no raio do mundo; guarda G2 do `Classificador` real do Degrau B vendo a suspensão;
bytecode `static final` dos três interruptores e classes sem Minecraft.

## 6. Não verificado

Nome do mundo em jogo (produção); momento do aviso de nome inexistente com mundos que carregam tarde; faixas finais dos números; teto do raio; raio 1 e 2 com o paralelo ligado.
Precisa de revisão do `revisor-concorrencia` (mapa que o Degrau B lê e suspensão que alimenta a G2).
