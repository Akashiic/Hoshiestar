/*
 * Hoshiestar: servidor hibrido Forge + Bukkit para Minecraft 1.7.10, fork do Crucible.
 * Copyright (C) 2026 Projeto Hoshiestar
 *
 * Este programa e software livre: voce pode redistribui-lo e/ou modifica-lo sob os termos da
 * GNU General Public License publicada pela Free Software Foundation, versao 3 da Licenca ou
 * (a seu criterio) qualquer versao posterior. Distribuido SEM QUALQUER GARANTIA.
 * Veja <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package hoshiestar.paralelo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A fase paralela ligada ao jogo (plano do Degrau B, passo 6): junta o nucleo de concorrencia do passo 5
 * ({@link Barreira}) com o lote, a juncao e as guardas dos passos 3 e 4. Nao cita o Minecraft: o jogo entra pelo
 * {@link Jogo} (no servidor, {@code ParaleloJogo}; nos testes, um jogo falso).
 *
 * <h3>O tick (thread do servidor)</h3>
 * {@link #abrir} (junto da classificacao, antes do laco de tiles): confere o monitor do gerenciador de plugins e abre a
 * barreira (MONTANDO). {@link #rodar} (depois do laco): fecha a vez do orcamento, tira a foto dos invariantes, publica os
 * lotes limpos, espera a barreira atendendo os pedidos delegados, confere os invariantes e entrega o tempo de cada lote.
 * Quem chama faz a {@link Juncao} e depois {@link #fechar}.
 *
 * <h3>As guardas em modo ativo</h3>
 * Com {@link Guardas#fase} em {@link Guardas#RODANDO}, cada guarda pergunta {@link #guarda}. A decisao continua sendo a de
 * {@link Guardas#decidir}; o que muda e a acao:
 * <ul>
 * <li>thread de regiao, operacao permitida no proprio dono: {@link #PASSA};</li>
 * <li>thread de regiao, operacao adiada: {@link #ADIA} (o gancho anota no lote DESTA thread);</li>
 * <li>thread de regiao, operacao proibida ou fora do dono: {@link #DELEGA} (o gancho chama {@link #delegar}: a operacao roda
 * na thread do servidor, com os outros trabalhadores parados);</li>
 * <li>thread do servidor: so roda codigo de jogo na fase quando atende um pedido; passa direto por todas as guardas;</li>
 * <li>qualquer outra thread, em escrita, carga de chunk ou salvamento: espera no portao e passa.</li>
 * </ul>
 *
 * <h3>Invariantes</h3>
 * <ol>
 * <li><b>Um ponto de chamada so para {@code Barreira.pedir} e um so para {@code Barreira.portao}</b> ({@link #delegar} e
 * {@link #esperarNoPortao}), e os dois passam sempre {@link #monitor}, nunca null (decisao 39f): com o monitor do
 * gerenciador de plugins declarado, a thread estranha que o segura no portao passa enquanto a thread do servidor atende um
 * pedido, com os trabalhadores parados. A thread do servidor NAO segura esse monitor enquanto a operacao roda (revisao do
 * passo 6, I2; ver {@code Barreira.executar}). Sem monitor, {@link #abrir} recusa e nenhuma fase roda.</li>
 * <li><b>Nenhum estado da fase e compartilhado entre threads de regiao.</b> O contexto de cada uma e o {@link Lote} que
 * ela esta ticando (lido de {@code ThreadRegiao.trabalhoDaVez()}): regiao, cache de regiao, contador de leituras e adiados
 * ficam no lote, que so essa thread escreve durante a fase.</li>
 * <li><b>O que os trabalhadores leem daqui nao muda durante a fase:</b> {@link #mundo}, {@link #mapa},
 * {@link #porRegiao} e {@link #amostra} sao escritos pela thread do servidor antes de {@code Barreira.rodar} publicar a
 * fase (a publicacao da a ordem) e so voltam a ser escritos depois de a barreira passar.</li>
 * <li><b>{@link Guardas#fase} so vale {@code RODANDO} em volta de {@code Barreira.rodar}</b>, e volta a FECHADA num
 * {@code finally}.</li>
 * <li><b>A foto dos invariantes so acusa o que uma thread de fora nao pode ter causado</b> (Hoshiestar, revisao final do
 * passo 9, I1 e m1). O portao so segura a ENTRADA de uma escrita de fora: a que esperou nele escreve depois de solto, a que
 * passou pela guarda antes da fase pode estar no meio da escrita, e nenhuma das duas avisa quando acabou (as guardas so tem
 * entrada). Por isso toda thread de fora que passa por uma guarda de escrita (com a fase rodando ou nao) deixa a hora em
 * {@link #escritaDeFora} ANTES de escrever, e a fase com uma dessas horas a menos de {@link #MARGEM_DE_FORA_NS} antes da
 * foto "antes" (ou depois dela) nao compara as fotos: a diferenca nao vira violacao e conta em
 * {@link #fasesSemConferencia}. Fase abortada, ou com a regra de parada ja chamada, tambem nao compara. A thread do
 * servidor, as threads de regiao e as de E/S de chunks nunca deixam hora: uma escrita delas nunca desliga a conferencia.</li>
 * </ol>
 *
 * <h3>Quem escreve cada campo</h3>
 * {@link #barreira} e {@link #monitor} ({@code volatile}): a thread do servidor, uma vez (primeiro {@link #abrir}); as
 * guardas de qualquer thread leem. {@link #mundo}, {@link #mapa}, {@link #porRegiao}, {@link #amostra},
 * {@link #todasAsLeituras}: thread do servidor, fora da fase. {@link #sinal} ({@code volatile}): qualquer thread escreve
 * um texto; a thread do servidor tira. Contadores: {@link AtomicLong}. {@link #paradaPedida} ({@code volatile}, so de
 * falso para verdadeiro), {@link #inicioDaParadaNs} e {@link #limiteDaParadaNs}: quem chama {@link #parar}, com
 * {@link #travaDaParada} (que so protege esses tres campos: nada e chamado com ela na mao).
 */
public final class FaseParalela {

    /** {@link #guarda}: a operacao segue pelo metodo original, nesta thread. */
    public static final int PASSA = 0;
    /** {@link #guarda}: operacao adiada; o gancho anota no lote da thread ({@link #loteDaThread}) e nao roda o metodo. */
    public static final int ADIA = 1;
    /** {@link #guarda}: violacao; o gancho chama {@link #delegar} e devolve o resultado, sem rodar o metodo aqui. */
    public static final int DELEGA = 2;

    /** Prazo fixo da parada forcada (plano, secao 7, regra 5): quanto a parada espera os trabalhadores antes de salvar. */
    public static final long PRAZO_DA_PARADA_NS = 10L * 1000000000L;

    /**
     * A marca do vigia enquanto a thread do servidor esta na barreira (secao 7 do plano: "fase paralela, N lotes"). E um
     * objeto de classe propria, e nao um texto, porque o relatorio do vigia mostra a CLASSE do objeto marcado: assim o
     * relatorio de tick lento diz "tile: FaseParalela$NaBarreira" em vez de "tile: String".
     */
    public static final class NaBarreira {
        public final int lotes;

        NaBarreira(int lotes) {
            this.lotes = lotes;
        }

        @Override
        public String toString() {
            return "fase paralela, " + lotes + " lote(s)";
        }
    }

    /** A marca da fase vazia (um objeto so: a fase vazia roda em todo tick e nao aloca nada para a marca). */
    private static final NaBarreira MARCA_VAZIA = new NaBarreira(0);

    /** {@link #motivo} quando a fase nao abre porque a regra de parada ja foi chamada. */
    static final String MOTIVO_PARADA = "parada do servidor pedida (a regra de parada ja foi chamada; nenhuma fase abre mais)";

    /** Prefixo do nome das threads de E/S de chunks do Forge ({@code ChunkIOProvider.newThread}). */
    public static final String PREFIXO_ES_DE_CHUNKS = "Chunk I/O Executor Thread";

    /**
     * Hoshiestar (revisao final do passo 9, I1): quanto tempo depois de uma thread de fora passar por uma guarda de escrita
     * a fase ainda nao compara as fotos dos invariantes. Cobre o caminho entre a guarda e a lista (a primeira ocorrencia
     * escreve a pilha no log: 17,6 ms medidos; carga de chunk) e a troca de thread do sistema operacional. E tambem o tempo
     * em que a conferencia fica cega depois de cada escrita de fora (a guarda continua delegando: so a rede de seguranca da
     * foto fica desligada). Escrita de fora que leva mais que isto entre a guarda e a lista ainda pode virar violacao falsa.
     */
    public static final long MARGEM_DE_FORA_NS = 1000000000L;

    /** Hoshiestar: as operacoes que, vindas de thread de fora, o portao seguraria (escrita, carga de chunk, salvamento, adiados). */
    private static final boolean[] DE_FORA_ESCREVE = new boolean[Guardas.N_OPS];

    static {
        for (Guardas.Op op : Guardas.Op.values()) {
            DE_FORA_ESCREVE[op.ordinal()] = Guardas.decidir(op, Guardas.MONTANDO, Guardas.ESTRANHA, -1, -2, false, false) == Guardas.Res.PORTAO;
        }
    }

    /** A fase que as guardas estaticas usam (o servidor instala uma no boot; os testes instalam a deles). */
    static volatile FaseParalela atual;
    /** O que a ultima parada achou (para o estado). */
    static volatile String ultimaParada;

    /**
     * O mapa de regioes do tick (o do orcamento), visto so como "secao -&gt; regiao". Uma secao tem 256 x 256 blocos
     * ({@code bloco >> 8}). Tem de ser imutavel: as threads de regiao leem durante a fase, sem trava.
     */
    public interface Regioes {
        /** O indice da regiao da secao, ou -1 se a secao nao e de nenhuma regiao. */
        int regiaoDaSecao(int secX, int secZ);
    }

    /** O que {@link #rodar} devolve: tudo o que a juncao e a politica precisam. */
    public static final class Resultado {
        /** Um {@link Andamento} FECHADO por lote entregue (os publicados e os que ja estavam sujos). */
        public final List<Andamento> andamentos = new ArrayList<Andamento>();
        /** Os pedidos delegados da fase: cada um e uma violacao. */
        public List<Pedido> pedidos = Collections.emptyList();
        /** Invariantes que mudaram entre a publicacao e a barreira (vazio = nenhum). */
        public List<String> invariantes = Collections.emptyList();
        /** A parada do servidor abortou esta fase. */
        public boolean abortada;
        /**
         * Hoshiestar (revisao final do passo 9, I1 e m1): por que as fotos dos invariantes nao foram comparadas nesta fase
         * (escrita de thread de fora perto da fase, ou parada do servidor), ou null (comparadas).
         */
        public String semConferencia;
        public int mortos, despejos;
        public long nsBarreira;

        /** Houve violacao: pedido delegado, ou invariante quebrado sem pedido que o explique (secao 3 do plano). */
        public boolean violou() {
            return !pedidos.isEmpty() || !invariantes.isEmpty();
        }
    }

    /** A operacao de um pedido delegado, com o que o registro da violacao precisa (as duas regioes, a posicao, onde rodou). */
    static final class Delegada<T> implements Operacao<T> {
        final Guardas.Op op;
        final int regiaoDoLote, regiaoAlvo, x, z;
        final boolean comPosicao;
        private final Operacao<T> original;
        private final Jogo jogo;
        /** Escritos pela thread que roda a operacao (a do servidor); lidos pela juncao depois da barreira. */
        volatile String rodouEm;
        volatile boolean primaria;

        Delegada(Guardas.Op op, int regiaoDoLote, int regiaoAlvo, boolean comPosicao, int x, int z, Operacao<T> original, Jogo jogo) {
            this.op = op;
            this.regiaoDoLote = regiaoDoLote;
            this.regiaoAlvo = regiaoAlvo;
            this.comPosicao = comPosicao;
            this.x = x;
            this.z = z;
            this.original = original;
            this.jogo = jogo;
        }

        @Override
        public T rodar() throws Throwable {
            rodouEm = Thread.currentThread().getName();
            try {
                primaria = jogo.ehThreadPrimaria();
            } catch (Throwable t) {
                primaria = false;
            }
            return original.rodar();
        }
    }

    private final Jogo jogo;
    private final int threads;
    private final long fatiaNs;
    private final Ambiente ambiente;

    private volatile Barreira barreira;
    private volatile Object monitor;
    private volatile String sinal;
    private volatile String motivo;

    private Object mundo;
    private Regioes mapa;
    private volatile Lote[] porRegiao = new Lote[0]; // Hoshiestar: volatile (revisao final do passo 9, m3: parar le de outra thread)
    private int amostra;
    private boolean todasAsLeituras;

    /** So a thread do servidor: os lotes foram entregues a barreira e ela ainda nao devolveu a fase. */
    private boolean publicou;

    /** Protege so os tres campos abaixo; nada e chamado com ela na mao. */
    private final Object travaDaParada = new Object();
    /** A regra de parada ja foi chamada ({@link #parar}): nenhuma fase abre mais. So de falso para verdadeiro. */
    private volatile boolean paradaPedida;
    /** Quando a primeira chamada de {@link #parar} chegou e quando o prazo dela vence ({@code System.nanoTime()}). */
    private long inicioDaParadaNs, limiteDaParadaNs;

    private final Invariantes.Foto antes = new Invariantes.Foto();
    private final Invariantes.Foto depois = new Invariantes.Foto();

    private final AtomicLong cPortaoEsperas = new AtomicLong();
    private final AtomicLong cEsDeChunks = new AtomicLong();
    private final AtomicLong cForaDeLugar = new AtomicLong();
    private final AtomicLong cLeiturasConferidas = new AtomicLong();
    private final AtomicLong cAdiadosNaFase = new AtomicLong();
    private final AtomicLong cRegistros = new AtomicLong();

    /**
     * Hoshiestar (revisao final do passo 9, I1): a hora ({@code System.nanoTime()}) em que uma thread de fora passou pela
     * ultima vez por uma guarda de escrita, e quantas vezes. Escrita: a hora antes do contador; leitura: o contador antes da
     * hora (quem ve o contador mudado ve a hora daquela passagem ou uma mais nova).
     */
    private volatile long ultimaDeForaNs;
    private final AtomicLong cEscritasDeFora = new AtomicLong();
    private final AtomicLong cFasesSemConferencia = new AtomicLong();
    private final AtomicLong cDiferencasDescontadas = new AtomicLong();
    /**
     * Hoshiestar (revisao da correcao do I1, m-C): a criacao desta fase conta como uma escrita de fora
     * ({@link #contarCriacaoComoEscritaDeFora}). Escrito pela thread do servidor ANTES de a fase ser publicada em
     * {@link #atual} (a publicacao {@code volatile} da a ordem) e so lido por ela, em {@link #rodar}.
     */
    private boolean criacaoComoDeFora;

    /**
     * Hoshiestar (revisao da correcao do I1, m-A): o aviso de diferenca descontada sai no maximo uma vez por este intervalo
     * (a primeira na hora). Os testes baixam.
     */
    static volatile long intervaloDoAvisoNs = 60L * 1000000000L;
    /** Hoshiestar (m-A): estado do limite do aviso. So a thread do servidor ({@link #rodar}): sem trava. */
    private boolean avisouDescontada;
    private long ultimoAvisoNs;
    private long descontadasSemAviso;

    /**
     * @param threads threads de regiao ({@code paralelo.threads}); a thread do servidor nao pega lote
     * @param fatiaNs fatia das esperas ({@code paralelo.aviso_espera_s}): so avisa, nunca libera
     */
    public FaseParalela(Jogo jogo, int threads, long fatiaNs) {
        if (jogo == null) {
            throw new NullPointerException("jogo");
        }
        this.jogo = jogo;
        this.threads = threads;
        this.fatiaNs = fatiaNs;
        final Jogo j = jogo;
        this.ambiente = new Ambiente() {
            @Override
            public void log(String linha) {
                j.log(linha);
            }

            @Override
            public void erro(String linha, Throwable causa) {
                j.erro(linha, causa);
            }

            /** So relogio (aviso do passo 5, secao 8.6): e chamado por um trabalhador enquanto a thread do servidor roda uma operacao. */
            @Override
            public long agora() {
                return System.nanoTime();
            }
        };
    }

    // ------------------------------------------------------------------------------------------------------------
    // thread do servidor: abrir, rodar, fechar
    // ------------------------------------------------------------------------------------------------------------

    /**
     * Antes do laco de tiles (W:2533), junto da classificacao. Devolve false, com {@link #motivo}, se a fase nao pode
     * abrir neste tick (quem chama nao despacha nada: tudo em serie, como o original): monitor do gerenciador de plugins
     * ausente ou trocado, ou a barreira recusou (abortada pela parada, encerrada, thread de regiao morta, juncao anterior
     * nao fechada). Uma fase esquecida em MONTANDO (tile em serie lancou) e descartada aqui, sem esperar ninguem.
     *
     * @param leituraAmostra {@code paralelo.leitura_amostra}: confere 1 a cada N leituras (0 = nenhuma)
     * @param todas confere todas as leituras (teste)
     */
    public boolean abrir(Object mundoDaFase, Regioes mapaDoTick, int leituraAmostra, boolean todas) {
        if (paradaPedida) {
            motivo = MOTIVO_PARADA; // tambem quando a parada chegou antes da primeira fase (sem barreira para marcar)
            return false;
        }
        Object m;
        try {
            m = jogo.monitorDePlugins();
        } catch (Throwable t) {
            m = null;
        }
        if (m == null) {
            motivo = "monitor do gerenciador de plugins ausente (sem ele nenhum pedido delegado nem portao e seguro)";
            return false;
        }
        Object antigo = monitor;
        if (antigo != null && antigo != m) {
            motivo = "o gerenciador de plugins foi trocado depois da primeira fase (o monitor declarado nao e mais o do callEvent)";
            return false;
        }
        if (mundoDaFase == null || mapaDoTick == null) {
            motivo = "sem mundo ou sem mapa de regioes neste tick";
            return false;
        }
        Barreira b = barreira;
        if (b == null) {
            monitor = m;
            b = Barreira.criar(threads, ambiente, fatiaNs, 0L); // pilha 0 = o padrao da JVM, o mesmo da thread do servidor
            barreira = b;
            if (paradaPedida) {
                // a parada chegou enquanto a barreira nascia e pode nao a ter visto (os dois campos sao volatile: ou este
                // teste ve a parada, ou a parada ve a barreira e a encerra)
                b.encerrar(0L);
                motivo = MOTIVO_PARADA;
                return false;
            }
        }
        if (!b.abrir()) {
            motivo = b.motivoDaRecusa();
            return false;
        }
        mundo = mundoDaFase;
        mapa = mapaDoTick;
        amostra = leituraAmostra;
        todasAsLeituras = todas;
        motivo = null;
        return true;
    }

    /**
     * Depois do laco de tiles (W:2594). So a thread do servidor, depois de um {@link #abrir} verdadeiro neste tick. Lote que
     * ja chega sujo (escrita em serie na regiao depois da classificacao) nao e publicado: volta fechado como SUJO e roda
     * inteiro, em serie, na juncao. Os outros vao para as threads de regiao. So volta com todos os lotes fechados. Lista
     * vazia (fase vazia) passa pela barreira sem acordar ninguem.
     *
     * @param lotes os lotes deste tick (cada regiao no maximo uma vez)
     * @param nRegioes quantas regioes o mapa do tick tem (tamanho da tabela regiao -&gt; lote)
     */
    public Resultado rodar(List<Lote> lotes, int nRegioes) {
        final Barreira b = barreira;
        if (b == null) {
            throw new IllegalStateException("rodar sem abrir");
        }
        final String eu = Thread.currentThread().getName();
        publicou = false;
        Resultado r = new Resultado();
        Lote[] tabela = new Lote[Math.max(nRegioes, 0)];
        List<Lote> limpos = new ArrayList<Lote>(lotes.size());
        for (Lote l : lotes) {
            if (l.regiao >= 0 && l.regiao < tabela.length) {
                tabela[l.regiao] = l;
            }
            if (l.sujo) {
                Andamento a = new Andamento(l);
                a.fechar(Andamento.Fim.SUJO, l.proximo, null, 0L, eu);
                r.andamentos.add(a);
            } else {
                limpos.add(l);
            }
        }
        porRegiao = tabela; // tabela nova a cada fase; ninguem a escreve depois daqui
        jogo.fecharVezDoOrcamento();
        final long antesNs = System.nanoTime(); // Hoshiestar: antes da foto (comparada com a hora da ultima escrita de fora)
        jogo.fotografar(antes);
        jogo.marcarVigia(limpos.isEmpty() ? MARCA_VAZIA : new NaBarreira(limpos.size()));
        Fase f;
        publicou = true; // daqui em diante uma thread de regiao pode estar dentro de um lote: so o fecho diz que acabou
        Guardas.fase = Guardas.RODANDO;
        try {
            f = b.rodar(limpos);
        } finally {
            Guardas.fase = Guardas.FECHADA; // juncao: em serie; o portao nao segura mais
            jogo.marcarVigia(null);
        }
        publicou = false; // a barreira passou: todos os lotes publicados estao fechados
        Andamento[] fechados = f.porChave();
        for (Andamento a : fechados) {
            r.andamentos.add(a);
        }
        r.pedidos = f.pedidos();
        r.abortada = f.abortada();
        r.mortos = f.mortos();
        r.despejos = f.despejos();
        r.nsBarreira = f.nsBarreira();
        // Daqui em diante nada pode impedir a volta do resultado: quem chama precisa dos fechos e dos pedidos para a juncao
        // e para a politica (um erro nosso aqui nao pode fazer uma violacao sumir)
        List<String> descontada = null; // Hoshiestar (revisao da correcao do I1, m-A): o aviso sai fora do try da conferencia
        try {
            jogo.fotografar(depois);
            List<String> dif = Invariantes.comparar(antes, depois);
            // Hoshiestar (revisao final do passo 9, I1 e m1): lido DEPOIS da foto "depois"
            String sem = semConferencia(r.abortada, antesNs);
            if (sem != null) {
                r.semConferencia = sem;
                cFasesSemConferencia.incrementAndGet();
                if (!dif.isEmpty() && r.pedidos.isEmpty()) {
                    cDiferencasDescontadas.incrementAndGet();
                    descontada = dif;
                }
            } else if (!dif.isEmpty() && r.pedidos.isEmpty()) {
                r.invariantes = dif; // com pedido, a mudanca ja conta como a mesma violacao (secao 3 do plano)
            }
        } catch (Throwable t) {
            r.invariantes = Collections.singletonList("a foto dos invariantes depois da barreira falhou (" + t.getClass().getName() + "): conta como quebrado");
            erroNaVolta("[paralelo] erro ao conferir os invariantes depois da barreira (conta como invariante quebrado)", t);
        }
        if (descontada != null) {
            try {
                avisarDescontada(f.numero, r.semConferencia, descontada);
            } catch (Throwable t) {
                // Hoshiestar (m-A): o aviso nunca vira violacao nem impede a volta do resultado
            }
        }
        for (Andamento a : fechados) {
            try {
                Andamento.Fecho fe = a.fecho(); // lido antes do lote: da a visao do que o trabalhador escreveu
                if (fe != null && fe.feitos > 0 && fe.ns > 0L) {
                    Lote l = (Lote) a.trabalho;
                    l.ns += fe.ns;
                    jogo.tempoDoLote(l.regiao, fe.ns);
                }
            } catch (Throwable t) {
                erroNaVolta("[paralelo] erro ao entregar o tempo de um lote ao orcamento", t);
            }
        }
        if (r.despejos > 0) {
            sinal("espera da barreira acima do aviso (" + r.despejos + " fatia(s) vencida(s) na fase " + f.numero + ")");
        }
        return r;
    }

    /**
     * {@link #rodar} lancou DEPOIS de entregar os lotes a barreira (erro interno, falta de memoria): nao se sabe se ha thread
     * de regiao dentro de um lote. Quem chama nao pode rodar esses lotes em serie (seria o mesmo tile em duas threads).
     */
    public boolean publicouSemVoltar() {
        return publicou;
    }

    /**
     * Hoshiestar (revisao final do passo 9, I1 e m1): por que esta fase nao compara as fotos, ou null. Thread do servidor,
     * depois da foto "depois". (1) A fase foi abortada, ou a regra de parada ja foi chamada (inclusive depois de a barreira
     * passar, quando a fase nao chega a ser marcada): o gancho de desligamento mexe nas listas enquanto salva. (2) Uma
     * thread de fora passou por uma guarda de escrita depois de {@code antesNs - MARGEM_DE_FORA_NS}: a escrita dela pode
     * ter caido entre as duas fotos.
     */
    private String semConferencia(boolean abortada, long antesNs) {
        if (abortada || paradaPedida) {
            return "parada do servidor (fase abortada ou regra de parada ja chamada)";
        }
        long n = cEscritasDeFora.get();
        if ((n > 0L || criacaoComoDeFora) && ultimaDeForaNs - antesNs > -MARGEM_DE_FORA_NS) {
            if (n == 0L) {
                // Hoshiestar (revisao da correcao do I1, m-C)
                return "fase criada a menos de " + MARGEM_DE_FORA_NS / 1000000L + " ms (escrita de fora em curso antes de a fase existir nao deixou hora)";
            }
            return "escrita de thread de fora a menos de " + MARGEM_DE_FORA_NS / 1000000L + " ms da fase (o portao so segura a entrada)";
        }
        return null;
    }

    /**
     * Hoshiestar (revisao da correcao do I1, m-C): a fase do servidor nasce no primeiro tick; uma thread de fora que passou por
     * uma guarda de escrita antes disso nao deixou hora (nao havia fase onde anotar) e pode escrever entre as fotos da primeira
     * fase. Chamado pela thread do servidor ANTES de publicar a fase em {@link #atual}: a criacao conta como uma escrita de
     * fora, e as fases que comecam menos de {@link #MARGEM_DE_FORA_NS} depois dela nao comparam as fotos (o mesmo limite de
     * uma escrita de fora anotada: a que leva mais que isso entre a guarda e a lista continua sendo o m-B).
     */
    void contarCriacaoComoEscritaDeFora() {
        ultimaDeForaNs = System.nanoTime();
        criacaoComoDeFora = true;
    }

    /**
     * Hoshiestar (revisao da correcao do I1, m-A): uma linha de log quando uma fase que nao comparou as fotos tinha diferenca
     * nelas (violacao falsa evitada ou real nao vista). A primeira sai na hora; depois no maximo uma por
     * {@link #intervaloDoAvisoNs}, com quantas ficaram sem linha. So a thread do servidor ({@link #rodar}).
     */
    private void avisarDescontada(long numero, String motivo, List<String> dif) {
        long agora = System.nanoTime();
        if (avisouDescontada && agora - ultimoAvisoNs < intervaloDoAvisoNs) {
            descontadasSemAviso++;
            return;
        }
        long caladas = descontadasSemAviso;
        avisouDescontada = true;
        ultimoAvisoNs = agora;
        descontadasSemAviso = 0L;
        jogo.log("[paralelo] fase " + numero + ": as fotos dos invariantes mudaram sem pedido delegado, mas a fase nao as comparou (" + motivo
                + "); listas que mudaram: " + dif + "; diferencas descontadas desde o boot " + cDiferencasDescontadas.get()
                + (caladas > 0L ? "; mais " + caladas + " desde o ultimo aviso, sem linha" : "")
                + " (no maximo 1 aviso por " + intervaloDoAvisoNs / 1000000000L + " s; contadores em 'hoshie paralelo estado')");
    }

    /** Fim da juncao (JUNCAO -&gt; FECHADA). Quem chamou {@link #abrir} chama isto num {@code finally}, com ou sem {@link #rodar}. */
    public void fechar() {
        Barreira b = barreira;
        if (b != null && b.estado() != Fase.Estado.RODANDO) {
            b.fechar();
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // guardas em modo ativo (qualquer thread; so chamadas com Guardas.fase == RODANDO)
    // ------------------------------------------------------------------------------------------------------------

    /**
     * O que fazer com a operacao nesta thread. {@code mundoDaChamada}: o mundo em que o metodo foi chamado (comparado por
     * identidade com o mundo da fase); {@code comPosicao}: {@code x} e {@code z} sao a posicao da operacao, em blocos.
     */
    public int guarda(Guardas.Op op, Object mundoDaChamada, boolean comPosicao, int x, int z, boolean temOuvinte) {
        Thread eu = Thread.currentThread();
        if (eu == Guardas.servidor) {
            return PASSA; // atendendo um pedido delegado: passa direto por todas as guardas (a violacao ja foi contada)
        }
        Lote l = loteDe(eu);
        if (l != null) {
            int alvo = comPosicao && mundoDaChamada == mundo ? regiao(l, x, z) : -2;
            Guardas.Res res = Guardas.decidir(op, Guardas.RODANDO, Guardas.REGIAO, l.regiao, alvo, false, temOuvinte);
            if (res == Guardas.Res.VIOLACAO) {
                return DELEGA;
            }
            if (res == Guardas.Res.ADIADO) {
                Guardas.contar(op, res);
                cAdiadosNaFase.incrementAndGet();
                return ADIA;
            }
            return PASSA;
        }
        if (eu instanceof ThreadRegiao) {
            cForaDeLugar.incrementAndGet(); // thread de regiao sem lote aberto nao roda codigo de jogo; se chegou aqui, passa
            return PASSA;
        }
        if (Congelar.TESTE) {
            Diagnostico.visto(op);
        }
        Guardas.Res res = Guardas.decidir(op, Guardas.RODANDO, Guardas.ESTRANHA, -1, -2, false, false);
        if (res == Guardas.Res.PORTAO) {
            esperarNoPortao(op, eu);
            if (!ehEsDeChunks(eu)) {
                carimbar(); // Hoshiestar (revisao final do passo 9, I1): depois do portao, antes da escrita
            }
        }
        return PASSA;
    }

    /**
     * Hoshiestar (revisao final do passo 9, I1): chamada pelas guardas de escrita com a fase FORA de {@code RODANDO}
     * (qualquer thread; com a fase rodando quem anota e {@link #guarda}). Thread de fora (nao e a do servidor, nem de regiao,
     * nem de E/S de chunks) numa operacao que o portao seguraria: anota a hora, antes da escrita. A fase cuja foto "antes"
     * vier a menos de {@link #MARGEM_DE_FORA_NS} dela nao compara as fotos. Sem fase instalada (modos sombra) ou na thread do
     * servidor: so duas leituras {@code volatile}.
     */
    public static void escritaDeFora(Guardas.Op op) {
        FaseParalela f = atual;
        if (f == null) {
            return;
        }
        Thread eu = Thread.currentThread();
        if (eu == Guardas.servidor || eu instanceof ThreadRegiao || !DE_FORA_ESCREVE[op.ordinal()] || ehEsDeChunks(eu)) {
            return;
        }
        f.carimbar();
    }

    private void carimbar() {
        ultimaDeForaNs = System.nanoTime();
        cEscritasDeFora.incrementAndGet();
    }

    /**
     * Guarda de leitura ({@code getBlock}, {@code getTileEntity}): o caminho mais quente do jogo. Confere 1 a cada
     * {@code leitura_amostra} leituras do lote (todas, em teste). Devolve true se a leitura e fora do dono e tem de ser
     * delegada. Thread que nao e de regiao: nunca.
     */
    public boolean leituraForaDoDono(Guardas.Op op, Object mundoDaChamada, int x, int z) {
        Thread eu = Thread.currentThread();
        if (!(eu instanceof ThreadRegiao)) {
            return false;
        }
        Lote l = loteDe(eu);
        if (l == null) {
            return false;
        }
        if (!todasAsLeituras) {
            int n = amostra;
            if (n <= 0 || ++l.leituras < n) {
                return false;
            }
            l.leituras = 0;
        }
        cLeiturasConferidas.incrementAndGet();
        int alvo = mundoDaChamada == mundo ? regiao(l, x, z) : -2;
        return alvo != l.regiao;
    }

    /**
     * Pedido delegado (secao 3 do plano): a thread de regiao entrega a operacao para a thread do servidor e espera. A
     * operacao (o metodo original) roda la, com os outros trabalhadores parados, e o que ela devolver ou lancar volta
     * aqui. Suja o lote da regiao alvo (operacao com posicao) ou todos os outros lotes da fase (operacao sem posicao:
     * evento, salvamento, lista de tiles; o codigo de terceiros que roda nela pode escrever em qualquer regiao).
     *
     * <p>Chamada por quem nao e uma thread de regiao com lote aberto (nao deveria: a guarda so manda delegar com lote),
     * roda a operacao ali mesmo.
     */
    public <T> T delegar(Guardas.Op op, Object mundoDaChamada, boolean comPosicao, int x, int z, Operacao<T> original) {
        Lote l = loteDe(Thread.currentThread());
        int regiaoDoLote = l == null ? -1 : l.regiao;
        int alvo = l != null && comPosicao && mundoDaChamada == mundo ? regiao(l, x, z) : -2;
        long[] sujar = l == null ? null : aSujar(l, op, alvo);
        Guardas.contar(op, Guardas.Res.VIOLACAO);
        // UNICO ponto de chamada de Barreira.pedir, sempre com o monitor do gerenciador de plugins (decisao 39f)
        return barreira.pedir(new Delegada<T>(op, regiaoDoLote, alvo, comPosicao, x, z, original, jogo), monitor, sujar);
    }

    /** As chaves dos lotes que a operacao suja. So le a tabela da fase (imutavel enquanto a fase roda). */
    private long[] aSujar(Lote meu, Guardas.Op op, int alvo) {
        Lote[] tabela = porRegiao;
        boolean porPosicao = op.categoria == Guardas.LEITURA || op.categoria == Guardas.DONO || op.sujaPorPosicao
                || op == Guardas.Op.CARGA_CHUNK || op == Guardas.Op.FALTA_CHUNK;
        if (porPosicao) {
            if (op.categoria == Guardas.LEITURA) {
                return null; // leitura nao suja ninguem
            }
            if (alvo >= 0 && alvo < tabela.length && tabela[alvo] != null && tabela[alvo] != meu) {
                return new long[] {tabela[alvo].chave()};
            }
            if (alvo != -2) {
                return null; // regiao alvo sem lote na fase (ou sem regiao): nada a sujar
            }
        }
        // sem posicao, ou em outro mundo: tudo o que nao e o lote de quem pede
        int n = 0;
        for (Lote l : tabela) {
            if (l != null && l != meu) {
                n++;
            }
        }
        if (n == 0) {
            return null;
        }
        long[] r = new long[n];
        int i = 0;
        for (Lote l : tabela) {
            if (l != null && l != meu) {
                r[i++] = l.chave();
            }
        }
        return r;
    }

    /**
     * Portao da thread estranha (secao 3 do plano): escrita, carga de chunk ou salvamento vindos de thread que nao e a do
     * servidor nem de regiao esperam a barreira passar. Thread de E/S de chunks nao espera (ver {@link #esDeChunks}).
     */
    private void esperarNoPortao(Guardas.Op op, Thread eu) {
        Barreira b = barreira;
        if (b == null) {
            return;
        }
        if (ehEsDeChunks(eu)) {
            esDeChunks(op, eu);
            return;
        }
        // UNICO ponto de chamada de Barreira.portao, sempre com o monitor do gerenciador de plugins (decisao 39f)
        int como = b.portao(monitor);
        if (como != Barreira.PORTAO_DIRETO) {
            cPortaoEsperas.incrementAndGet();
            if (Guardas.contar(op, Guardas.Res.PORTAO)) {
                registrar("[paralelo] portao: a thread '" + eu.getName() + "' chegou a guarda de " + op.texto + " com a fase rodando e "
                        + (como == Barreira.PORTAO_ESPEROU ? "esperou a barreira" : como == Barreira.PORTAO_MONITOR
                                ? "passou pela excecao do monitor do gerenciador de plugins (todos os trabalhadores parados)"
                                : "passou porque a fase foi abortada (parada do servidor)")
                        + ". Primeira vez desta operacao; as proximas so somam.", new Throwable("pilha da thread estranha"));
            }
        }
    }

    /** A thread e do executor de E/S de chunks do Forge? */
    public static boolean ehEsDeChunks(Thread t) {
        String n = t.getName();
        return n != null && n.startsWith(PREFIXO_ES_DE_CHUNKS);
    }

    /**
     * Thread de E/S de chunks numa guarda com a fase rodando. Ela NAO espera no portao: a thread do servidor, atendendo
     * um pedido de carga de chunk, pode estar esperando justamente o estagio 1 desta thread
     * ({@code AsynchronousExecutor.Task.initSync}), e as duas ficariam presas. O estagio 1 monta um chunk que ainda nao
     * foi publicado (so esta thread o ve). Passa, conta, registra a pilha da primeira vez e levanta um sinal: a dimensao
     * fica em sombra por {@code sinal_ticks}.
     */
    private void esDeChunks(Guardas.Op op, Thread eu) {
        if (cEsDeChunks.incrementAndGet() == 1L) {
            registrar("[paralelo] a thread de E/S de chunks '" + eu.getName() + "' chegou a guarda de " + op.texto + " com a fase rodando."
                    + " Ela nao espera no portao (a thread do servidor pode estar esperando por ela); a dimensao fica em sombra por"
                    + " sinal_ticks. Primeira vez; as proximas so somam.", new Throwable("pilha da thread de E/S de chunks"));
        }
        sinal("thread de E/S de chunks chegou a uma guarda com a fase rodando (" + op.texto + ")");
    }

    /** O lote que a thread esta ticando nesta fase, ou null (thread que nao e de regiao desta fase, ou fora de um lote). */
    public Lote loteDaThread() {
        return loteDe(Thread.currentThread());
    }

    private Lote loteDe(Thread t) {
        if (t instanceof ThreadRegiao) {
            ThreadRegiao tr = (ThreadRegiao) t;
            if (tr.barreira() == barreira) {
                Trabalho w = tr.trabalhoDaVez();
                if (w instanceof Lote) {
                    return (Lote) w;
                }
            }
        }
        return null;
    }

    /** A regiao do bloco, com o cache do PROPRIO lote (nunca um cache compartilhado entre threads). */
    private int regiao(Lote l, int bx, int bz) {
        int sx = bx >> 8, sz = bz >> 8;
        long ch = ((long) sx << 32) ^ (sz & 0xffffffffL);
        if (!l.cacheOk || ch != l.cacheChave) {
            l.cacheRegiao = mapa.regiaoDaSecao(sx, sz);
            l.cacheChave = ch;
            l.cacheOk = true;
        }
        return l.cacheRegiao;
    }

    // ------------------------------------------------------------------------------------------------------------
    // parada do servidor (qualquer thread)
    // ------------------------------------------------------------------------------------------------------------

    /**
     * A regra de parada (plano, secao 7). Chamada no comeco de {@code stopServer} (MS:561), antes de os plugins serem
     * desligados e de qualquer salvamento, e no comeco do reinicio pelo script quando quem o pede nao e a thread do servidor
     * (o vigia do Spigot; revisao do passo 6, I1). Na thread do servidor (comando {@code stop}, crash): nunca ha fase
     * rodando; a fase esquecida em MONTANDO e descartada e as threads de regiao acabam. Em outra thread, com a fase rodando
     * (o gancho de desligamento desistiu de esperar o laco, ou o vigia do Spigot pediu a saida): levanta "fase abortada"
     * (ninguem pega outro tile, nenhuma fase nova abre, os pedidos pendentes ainda sao atendidos), espera os trabalhadores
     * e volta; quem chamou segue e salva. Nenhuma espera daqui e sem limite.
     *
     * <p><b>O prazo e um so para o servidor inteiro.</b> A primeira chamada marca o limite ({@code agora + prazoNs}); as
     * seguintes, de qualquer thread (o {@code stopServer} do gancho depois do vigia, ou as duas ao mesmo tempo), so esperam
     * o que resta dele, e mesmo com resto zero tiram a foto de novo e repetem a lista no log: e a chamada do
     * {@code stopServer} que vem logo antes do salvamento. Depois da primeira chamada nenhuma fase abre mais, mesmo que
     * ela tenha chegado antes da primeira fase ({@link #abrir}).
     *
     * @return o que e suspeito nesta chamada (vazia = nada): a descricao de cada lote com trabalhador ainda no meio de um
     *         tile e, se a thread do servidor esta no meio de uma operacao delegada, a operacao e a regiao alvo. Trabalhador
     *         que nao acabou mas nao tinha lote aberto nao entra (aviso do passo 5, secao 8.6)
     */
    public List<String> parar(long prazoNs) {
        final long agora = System.nanoTime();
        final boolean primeira;
        final long inicio;
        long resta;
        synchronized (travaDaParada) {
            primeira = !paradaPedida;
            if (primeira) {
                inicioDaParadaNs = agora;
                limiteDaParadaNs = agora + Math.max(prazoNs, 0L);
                paradaPedida = true;
            }
            inicio = inicioDaParadaNs;
            resta = limiteDaParadaNs - agora;
        }
        if (resta < 0L) {
            resta = 0L;
        }
        Barreira b = barreira;
        List<String> suspeitas = new ArrayList<String>();
        if (b == null) {
            return suspeitas;
        }
        boolean rodando = b.estado() == Fase.Estado.RODANDO;
        Lote[] tabela = porRegiao; // volatile (Hoshiestar, m3): a tabela da fase que a parada encontrou
        List<Preso> presos = b.encerrar(resta);
        int semLote = 0;
        for (Preso p : presos) {
            if (!p.temLote || !("rodando".equals(p.estado) || "pedindo".equals(p.estado))) {
                // nao e regiao suspeita: a thread nao acabou no prazo, mas nao estava no meio de um tile (sem lote aberto,
                // ou parada num ponto seguro, entre dois tiles)
                semLote++;
                continue;
            }
            int regiao = -1;
            for (Lote l : tabela) {
                if (l != null && l.chave() == p.chave) {
                    regiao = l.regiao;
                    break;
                }
            }
            suspeitas.add("regiao " + regiao + ", lote " + p.chave + ", tile " + p.item + " de " + p.tamanho + ": " + p.descricao
                    + " (thread " + p.thread + ", " + p.estado + ")");
        }
        // a thread do servidor no meio de uma operacao delegada (o pedido de um trabalhador que nao voltou): ela esta
        // escrevendo na regiao alvo, que pode nao ser a de quem pediu (essa ja esta na lista, como "pedindo")
        String atendendo = null;
        try {
            Pedido ps = b.emServico();
            if (ps != null && b.estado() == Fase.Estado.RODANDO) {
                atendendo = descreverAtendimento(ps);
                suspeitas.add(atendendo);
            }
        } catch (Throwable t) {
            // so texto: nunca impede a parada
        }
        final long desdeOInicio = (System.nanoTime() - inicio) / 1000000000L;
        ultimaParada = (rodando ? "com a fase rodando; " : "sem fase rodando; ") + (suspeitas.isEmpty() ? "nenhuma regiao suspeita"
                : suspeitas.size() + " regiao(oes) suspeita(s): " + suspeitas)
                + (primeira ? "" : " (a regra de parada ja tinha sido chamada ha " + desdeOInicio + " s; o prazo nao recomecou)");
        if (rodando || !suspeitas.isEmpty()) {
            StringBuilder sb = new StringBuilder("[paralelo] parada do servidor com a fase rodando: fase abortada; ");
            if (suspeitas.isEmpty()) {
                sb.append("todos os trabalhadores pararam entre dois tiles dentro do prazo de ").append(prazoNs / 1000000000L)
                        .append(" s. Nenhuma regiao suspeita.");
            } else {
                sb.append(suspeitas.size() - (atendendo == null ? 0 : 1)).append(" trabalhador(es) continuam no meio de um tile depois de ")
                        .append(primeira ? prazoNs / 1000000000L : desdeOInicio)
                        .append(" s. O servidor salva assim mesmo (decisao 38d). CONSERVACAO SUSPEITA so nestas regioes:");
                for (String su : suspeitas) {
                    sb.append("\n  ").append(su);
                }
            }
            if (semLote > 0) {
                sb.append("\n  (").append(semLote).append(" thread(s) de regiao nao acabaram no prazo, mas fora de um tile: nao sao regiao suspeita)");
            }
            if (!primeira) {
                sb.append("\n  (a regra de parada ja tinha sido chamada ha ").append(desdeOInicio)
                        .append(" s, por outra chamada; o prazo de ").append(prazoNs / 1000000000L).append(" s e um so e nao recomecou)");
            }
            try {
                jogo.log(sb.toString());
            } catch (Throwable t) {
                // o log nao pode impedir a parada
            }
        }
        return suspeitas;
    }

    /** O texto, para a lista de suspeitas, do pedido delegado que a thread do servidor esta atendendo na hora da parada. */
    private static String descreverAtendimento(Pedido ps) {
        StringBuilder sb = new StringBuilder("thread do servidor no meio de uma operacao delegada que nao voltou");
        Object o = ps.op;
        if (o instanceof Delegada) {
            Delegada<?> d = (Delegada<?>) o;
            sb.append(": ").append(d.op.texto);
            if (d.comPosicao) {
                sb.append(" em x=").append(d.x).append(", z=").append(d.z);
            }
            sb.append(d.regiaoAlvo >= 0 ? "; regiao alvo " + d.regiaoAlvo
                    : d.regiaoAlvo == -1 ? "; alvo fora de qualquer regiao do mapa" : "; sem posicao ou em outro mundo: pode ter escrito em qualquer regiao");
        }
        sb.append(" (").append(ps).append(")");
        return sb.toString();
    }

    // ------------------------------------------------------------------------------------------------------------
    // sinais, registro e leitura
    // ------------------------------------------------------------------------------------------------------------

    /** Levanta um sinal (qualquer thread): a thread do servidor o tira no proximo tick e fecha o portao da dimensao. */
    public void sinal(String texto) {
        sinal = texto;
    }

    /** Thread do servidor: tira o sinal pendente (ou null). */
    public String tirarSinal() {
        String s = sinal;
        if (s != null) {
            sinal = null;
        }
        return s;
    }

    private void erroNaVolta(String linha, Throwable t) {
        try {
            jogo.erro(linha, t);
        } catch (Throwable t2) {
            // o log nunca impede a volta do resultado
        }
    }

    private void registrar(String linha, Throwable pilha) {
        cRegistros.incrementAndGet();
        try {
            jogo.erro(linha, pilha);
        } catch (Throwable t) {
            // o log nunca derruba a guarda
        }
    }

    /** Por que o ultimo {@link #abrir} recusou (null = abriu). */
    public String motivo() {
        return motivo;
    }

    /** A barreira (null antes da primeira fase). */
    public Barreira barreira() {
        return barreira;
    }

    /** O monitor declarado em todo pedido e todo portao (null antes da primeira fase). */
    public Object monitor() {
        return monitor;
    }

    public int threads() {
        return threads;
    }

    public long esperasNoPortao() {
        return cPortaoEsperas.get();
    }

    public long esDeChunksNaGuarda() {
        return cEsDeChunks.get();
    }

    public long foraDeLugar() {
        return cForaDeLugar.get();
    }

    public long leiturasConferidas() {
        return cLeiturasConferidas.get();
    }

    public long adiadosNaFase() {
        return cAdiadosNaFase.get();
    }

    /** Hoshiestar (revisao final do passo 9, I1): passagens de thread de fora por guardas de escrita (com hora anotada). */
    public long escritasDeFora() {
        return cEscritasDeFora.get();
    }

    /** Hoshiestar (revisao final do passo 9, I1 e m1): fases que nao compararam as fotos dos invariantes. */
    public long fasesSemConferencia() {
        return cFasesSemConferencia.get();
    }

    /** Hoshiestar: dessas fases, as em que as fotos eram diferentes (sem pedido): violacao falsa evitada ou real nao vista. */
    public long diferencasDescontadas() {
        return cDiferencasDescontadas.get();
    }
}
