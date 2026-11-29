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

import hoshiestar.teste.Verifica;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;

import static hoshiestar.paralelo.ApoioNucleo.COMPLETO;
import static hoshiestar.paralelo.ApoioNucleo.MS;
import static hoshiestar.paralelo.ApoioNucleo.SEG;
import static hoshiestar.paralelo.ApoioNucleo.Vigia;
import static hoshiestar.paralelo.ApoioNucleo.dormir;
import static hoshiestar.paralelo.ApoioNucleo.esperar;
import static hoshiestar.paralelo.ApoioNucleo.gastar;
import static hoshiestar.paralelo.ApoioNucleo.seg;

/**
 * Passo 6 do plano do Degrau B: os casos do nucleo de concorrencia (passo 5) repetidos com as classes que o servidor usa
 * de verdade, ligadas ao jogo so pela interface {@link Jogo}: {@link FaseParalela} (guardas em modo ativo, pedido
 * delegado, portao, parada), {@link Lote} (o contexto de cada thread de regiao), {@link Juncao} e {@link Guardas}. O jogo
 * aqui e falso (um mundo de contadores); as chamadas as guardas sao feitas como os patches fazem: primeiro a guarda, e,
 * se ela mandar delegar, o pedido com "o metodo original" como operacao.
 *
 * <p>O caso "thread de regiao que morre" do passo 5 nao se monta com estas classes: o {@code Lote} nao deixa nada escapar
 * de {@code ticar} e o {@code Ambiente} da {@code FaseParalela} e so relogio. Ele continua coberto pelo
 * {@code TesteNucleoCasos} (a barreira) e pelo {@code TesteJuncao} (o fecho MORREU na juncao).
 */
public final class TesteFaseParalela {

    private static final long FATIA = COMPLETO ? 5L * SEG : 100L * MS;
    private static final Object MUNDO = new Object();
    private static final int NREG = 16;

    private static Verifica v;

    private TesteFaseParalela() {
    }

    // ---- o jogo falso

    static final class JogoFalso implements Jogo {
        final Object monitor = new Object();
        volatile Object monitorDaVez = monitor;
        final ConcurrentLinkedQueue<String> linhas = new ConcurrentLinkedQueue<String>();
        final AtomicLongArray tempo = new AtomicLongArray(NREG);
        final AtomicIntegerArray entregas = new AtomicIntegerArray(NREG);
        final AtomicInteger fechouVez = new AtomicInteger(), entregasForaDoServidor = new AtomicInteger(), fotos = new AtomicInteger();
        final List<Object> marcas = Collections.synchronizedList(new ArrayList<Object>());
        /** O que a foto dos invariantes le (um tile que mexe aqui "quebra um invariante" sem passar por guarda). */
        final AtomicInteger entidades = new AtomicInteger();
        volatile Thread servidor;
        volatile boolean vezLanca, fotoDepoisLanca, tempoLanca;

        @Override
        public void log(String linha) {
            linhas.add(linha);
        }

        @Override
        public void erro(String linha, Throwable causa) {
            linhas.add(linha);
        }

        @Override
        public Object monitorDePlugins() {
            return monitorDaVez;
        }

        @Override
        public void fecharVezDoOrcamento() {
            fechouVez.incrementAndGet();
            if (vezLanca) {
                throw new IllegalStateException("orcamento falso lancou");
            }
        }

        @Override
        public void tempoDoLote(int regiao, long ns) {
            if (Thread.currentThread() != servidor) {
                entregasForaDoServidor.incrementAndGet();
            }
            if (tempoLanca) {
                throw new IllegalStateException("entrega de tempo falsa lancou");
            }
            tempo.addAndGet(regiao, ns);
            entregas.incrementAndGet(regiao);
        }

        @Override
        public void fotografar(Invariantes.Foto foto) {
            int n = fotos.incrementAndGet();
            if (fotoDepoisLanca && n % 2 == 0) {
                throw new IllegalStateException("foto falsa lancou");
            }
            foto.tirar(this, 1, this, 0, this, entidades.get(), 7L, 0, this, false);
        }

        @Override
        public void marcarVigia(Object marca) {
            marcas.add(marca == null ? "(null)" : marca);
        }

        @Override
        public boolean ehThreadPrimaria() {
            return Thread.currentThread() == servidor;
        }

        int conta(String trecho) {
            int n = 0;
            for (String s : linhas) {
                if (s.contains(trecho)) {
                    n++;
                }
            }
            return n;
        }
    }

    static final FaseParalela.Regioes REGIOES = new FaseParalela.Regioes() {
        @Override
        public int regiaoDaSecao(int secX, int secZ) {
            return secZ == 0 && secX >= 0 && secX < NREG ? secX : -1;
        }
    };

    // ---- o mundo falso

    interface Acao {
        void rodar(T t) throws Throwable;
    }

    static final class T {
        final int regiao, n;
        final AtomicInteger ticks = new AtomicInteger();
        volatile Thread ticouEm;
        volatile boolean valido = true, interrompidaDepois;
        volatile Acao acao;

        T(int regiao, int n) {
            this.regiao = regiao;
            this.n = n;
        }

        @Override
        public String toString() {
            return "tile " + regiao + "/" + n;
        }
    }

    /** Threads de regiao dentro de um item e NAO paradas num pedido delegado. Uma operacao delegada tem de ver zero. */
    static final AtomicInteger ATIVOS = new AtomicInteger();
    /** Vezes em que uma operacao delegada rodou com outro trabalhador ativo, fora da thread do servidor, ou as duas. */
    static final AtomicInteger JUNTOS = new AtomicInteger(), FORA_DO_SERVIDOR = new AtomicInteger(), DOIS_NO_LOTE = new AtomicInteger();
    static final AtomicIntegerArray BLOCOS = new AtomicIntegerArray(NREG);
    static final AtomicIntegerArray DENTRO_DO_LOTE = new AtomicIntegerArray(NREG);
    static final List<String> ORDEM = Collections.synchronizedList(new ArrayList<String>());
    static volatile boolean anotarOrdem;

    static FaseParalela fp;
    static JogoFalso jogo;

    static final Lote.Ticador TICADOR = new Lote.Ticador() {
        @Override
        public boolean vivo(Object tile, boolean serie) {
            return ((T) tile).valido;
        }

        @Override
        public void ticar(Object tile) throws Throwable {
            T t = (T) tile;
            boolean regiao = Thread.currentThread() instanceof ThreadRegiao;
            if (regiao) {
                ATIVOS.incrementAndGet();
                if (DENTRO_DO_LOTE.incrementAndGet(t.regiao) != 1) {
                    DOIS_NO_LOTE.incrementAndGet();
                }
            }
            try {
                t.ticks.incrementAndGet();
                t.ticouEm = Thread.currentThread();
                if (anotarOrdem) {
                    ORDEM.add(t.regiao + "/" + t.n);
                }
                Acao a = t.acao;
                if (a != null) {
                    a.rodar(t);
                }
            } finally {
                if (regiao) {
                    DENTRO_DO_LOTE.decrementAndGet(t.regiao);
                    ATIVOS.decrementAndGet();
                }
            }
        }

        @Override
        public String descrever(Object tile) {
            return String.valueOf(tile);
        }
    };

    // ---- as chamadas do jogo, como os patches fazem: a guarda e, se ela mandar, o pedido com o metodo original

    static int x(int regiao) {
        return regiao * 256 + 8;
    }

    /** "setBlock" falso na regiao alvo. Devolve o novo valor do bloco. */
    static int escrever(final int alvo, final int valor) throws Throwable {
        Operacao<Integer> original = new Operacao<Integer>() {
            @Override
            public Integer rodar() throws Throwable {
                return Integer.valueOf(escreverOriginal(alvo, valor));
            }
        };
        if (Guardas.fase == Guardas.RODANDO && fp.guarda(Guardas.Op.ESCREVER_BLOCO, MUNDO, true, x(alvo), 8, false) == FaseParalela.DELEGA) {
            return pedir(Guardas.Op.ESCREVER_BLOCO, true, x(alvo), original).intValue();
        }
        return original.rodar().intValue();
    }

    /** O "metodo original": confere que roda sozinho e passa de novo pela guarda (na thread do servidor ela passa direto). */
    static int escreverOriginal(int alvo, int valor) {
        if (Guardas.fase == Guardas.RODANDO) {
            if (fp.guarda(Guardas.Op.ESCREVER_BLOCO, MUNDO, true, x(alvo), 8, false) != FaseParalela.PASSA) {
                throw new AssertionError("a guarda nao passou direto dentro da operacao delegada");
            }
            if (Thread.currentThread() != jogo.servidor && !(Thread.currentThread() instanceof ThreadRegiao)) {
                // thread estranha que passou pelo portao: escreve fora da fase (ou pela excecao do monitor)
            } else if (Thread.currentThread() != jogo.servidor) {
                FORA_DO_SERVIDOR.incrementAndGet();
            }
            if (Thread.currentThread() == jogo.servidor && ATIVOS.get() != 0) {
                JUNTOS.incrementAndGet();
            }
        }
        return BLOCOS.addAndGet(alvo, valor);
    }

    /** O pedido delegado: quem pede fica parado (sai da conta dos ativos) ate a resposta. */
    static <R> R pedir(Guardas.Op op, boolean comPosicao, int bx, Operacao<R> original) {
        boolean regiao = Thread.currentThread() instanceof ThreadRegiao;
        if (regiao) {
            ATIVOS.decrementAndGet();
        }
        try {
            return fp.delegar(op, MUNDO, comPosicao, bx, 8, original);
        } finally {
            if (regiao) {
                ATIVOS.incrementAndGet();
            }
        }
    }

    /** Operacao sem posicao (evento, salvamento): guarda e pedido. */
    static <R> R semPosicao(Guardas.Op op, Operacao<R> original) throws Throwable {
        // o evento do Bukkit so e violacao com ouvinte (quem olha os ouvintes e o adaptador); aqui o evento sempre tem ouvinte
        if (Guardas.fase == Guardas.RODANDO && fp.guarda(op, null, false, 0, 0, op == Guardas.Op.EVENTO_BUKKIT) == FaseParalela.DELEGA) {
            return pedir(op, false, 0, original);
        }
        return original.rodar();
    }

    /** Ponto adiado (evento de bloco): a guarda manda anotar no lote DA THREAD. */
    static void adiar(final int regiaoDoTile, final List<String> aplicados, final String marca) {
        if (Guardas.fase == Guardas.RODANDO && fp.guarda(Guardas.Op.EVENTO_BLOCO, MUNDO, true, x(regiaoDoTile), 8, false) == FaseParalela.ADIA) {
            fp.loteDaThread().adiar(new Adiado() {
                @Override
                public void aplicar() {
                    aplicados.add(marca + (Thread.currentThread() == jogo.servidor ? "" : " FORA DA THREAD DO SERVIDOR"));
                }

                @Override
                public String descrever() {
                    return marca;
                }
            });
            return;
        }
        aplicados.add(marca + " (direto)");
    }

    // ---- montagem

    static void novo(int threads, long fatia) {
        ATIVOS.set(0);
        JUNTOS.set(0);
        FORA_DO_SERVIDOR.set(0);
        DOIS_NO_LOTE.set(0);
        ORDEM.clear();
        anotarOrdem = false;
        for (int i = 0; i < NREG; i++) {
            BLOCOS.set(i, 0);
            DENTRO_DO_LOTE.set(i, 0);
        }
        Guardas.zerar();
        jogo = new JogoFalso();
        jogo.servidor = Thread.currentThread();
        Guardas.servidor = Thread.currentThread();
        fp = new FaseParalela(jogo, threads, fatia);
        FaseParalela.atual = fp;
    }

    static void fim() {
        List<String> suspeitas = fp.parar(5L * SEG);
        v.sim(suspeitas.isEmpty(), "parar no fim do caso: nenhuma regiao suspeita " + suspeitas);
        Barreira b = fp.barreira();
        if (b != null) {
            boolean vivas = false;
            for (int i = 0; i < b.threads(); i++) {
                vivas |= b.thread(i).isAlive();
            }
            v.sim(!vivas, "parar no fim do caso: nenhuma thread de regiao sobrou");
        }
        v.igual(Guardas.FECHADA, Guardas.fase, "no fim do caso a fase das guardas esta FECHADA");
    }

    static List<T> tiles(int regiao, int n) {
        List<T> l = new ArrayList<T>();
        for (int i = 0; i < n; i++) {
            l.add(new T(regiao, i));
        }
        return l;
    }

    static Lote lote(List<T> ts) {
        Lote l = new Lote(ts.get(0).regiao, TICADOR);
        for (T t : ts) {
            l.adicionar(t, t.regiao);
        }
        return l;
    }

    static FaseParalela.Resultado ultimo;
    static Juncao.Resultado juncao;
    static int amostra;
    static boolean todas = true;

    static boolean tick(List<Lote> lotes) {
        Guardas.servidor = Thread.currentThread();
        if (!fp.abrir(MUNDO, REGIOES, amostra, todas)) {
            return false;
        }
        try {
            ultimo = fp.rodar(lotes, NREG);
            juncao = Juncao.juntar(ultimo.andamentos, !ultimo.abortada); // como o servidor: fase abortada nao roda resto nenhum
        } finally {
            fp.fechar();
        }
        return true;
    }

    static Andamento andamentoDe(int regiao) {
        for (Andamento a : ultimo.andamentos) {
            if (((Lote) a.trabalho).regiao == regiao) {
                return a;
            }
        }
        return null;
    }

    static Acao girar(final int giros) {
        return new Acao() {
            @Override
            public void rodar(T t) {
                gastar(t.regiao * 31L + t.n, giros);
            }
        };
    }

    static Thread solta(String nome, Runnable r) {
        Thread t = new Thread(r, nome);
        t.setDaemon(true);
        t.start();
        return t;
    }

    static void aguardar(CountDownLatch l) {
        try {
            if (!l.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("o teste esperou 20 s por um passo que nao veio");
            }
        } catch (InterruptedException e) {
            throw new IllegalStateException("teste interrompido", e);
        }
    }

    // ---- os casos

    private interface Caso {
        void rodar() throws Throwable;
    }

    private static void caso(String nome, long segundos, Caso c) {
        System.out.println("-- " + nome);
        Vigia.prazo(nome, segundos);
        long t0 = System.nanoTime();
        try {
            c.rodar();
        } catch (Throwable t) {
            v.erro(nome, t);
        }
        Thread.interrupted();
        Guardas.fase = Guardas.FECHADA;
        System.out.println("   (" + seg(System.nanoTime() - t0) + ")");
    }

    public static void main(String[] args) {
        v = new Verifica("TesteFaseParalela (" + (COMPLETO ? "completo: fatia de 5 s" : "rapido: fatia de 100 ms") + ")");
        Vigia.ligar();
        try {
            caso("fase vazia", 60, TesteFaseParalela::faseVazia);
            for (int th = 1; th <= 4; th++) {
                final int threads = th;
                caso("cada lote exatamente uma vez, " + th + " thread(s)", 120, () -> cadaLoteUmaVez(threads));
            }
            caso("ordem de pega pelo custo do orcamento", 30, TesteFaseParalela::ordemPeloCusto);
            caso("adiados no lote da propria thread", 120, TesteFaseParalela::adiadosPorThread);
            caso("leituras: amostra e cache de regiao por lote", 120, TesteFaseParalela::leituras);
            caso("erro num tile", 30, TesteFaseParalela::erroNoTile);
            caso("lote que dorme (despejos, sem interrupcao)", 120, TesteFaseParalela::dorme);
            caso("pedido delegado: roda na thread do servidor, sozinho", 60, TesteFaseParalela::pedidoNoServidor);
            caso("pedido delegado: a excecao volta para quem pediu", 30, TesteFaseParalela::pedidoComExcecao);
            caso("dois pedidos juntos: menor chave primeiro", 60, TesteFaseParalela::doisPedidos);
            caso("pedido aninhado", 30, TesteFaseParalela::aninhado);
            caso("espera longa nunca libera a operacao", 120, TesteFaseParalela::esperaLonga);
            caso("pedido sem posicao suja todos os outros lotes", 60, TesteFaseParalela::semPosicaoSujaTodos);
            caso("trabalhador sem monitor ao pedir", 30, TesteFaseParalela::semMonitorAoPedir);
            caso("portao: thread estranha espera a barreira", 60, TesteFaseParalela::portao);
            caso("portao: thread estranha com o monitor e um pedido delegado", 60, TesteFaseParalela::portaoComMonitor);
            caso("monitor do gerenciador de plugins ausente ou trocado: a fase nao abre", 30, TesteFaseParalela::monitorAusente);
            caso("thread de E/S de chunks numa guarda: nao espera, sinal", 30, TesteFaseParalela::esDeChunks);
            caso("invariante da fase quebrado", 30, TesteFaseParalela::invariante);
            caso("lote sujo antes da fase nao e publicado", 30, TesteFaseParalela::sujoAntes);
            caso("tempo dos lotes e espera de teste", 60, TesteFaseParalela::tempoEEspera);
            caso("erro nosso antes de publicar e depois da barreira", 30, TesteFaseParalela::errosNossos);
            caso("parada na thread do servidor (fase esquecida em MONTANDO)", 30, TesteFaseParalela::pararNoServidor);
            caso("parada vinda de outra thread, todos param", 60, TesteFaseParalela::pararDeFora);
            caso("parada vinda de outra thread, um trabalhador preso", 60, TesteFaseParalela::pararComPreso);
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }

    /** Fase vazia: passa pela barreira sem acordar ninguem; contadores em zero; a fase das guardas volta a FECHADA. */
    static void faseVazia() {
        novo(3, FATIA);
        final int n = 2000;
        int ruins = 0;
        for (int i = 0; i < n; i++) {
            if (!tick(new ArrayList<Lote>()) || ultimo == null || !ultimo.andamentos.isEmpty() || ultimo.violou() || ultimo.despejos != 0) {
                ruins++;
            }
        }
        v.igual(0, ruins, "fase vazia: abre em todo tick, sem lotes, sem violacao e sem despejo");
        Barreira b = fp.barreira();
        v.igual((long) n, b.fases(), "fase vazia: uma fase por tick");
        v.igual((long) n, b.fasesVazias(), "fase vazia: todas vazias");
        v.igual(0L, b.acordados(), "fase vazia: nenhuma thread de regiao acordada");
        v.igual(0L, b.pedidos() + b.esperasNoPortao() + b.despejos() + b.mortos(), "fase vazia: pedidos, portao, despejos e mortes em zero");
        v.igual(n, jogo.fechouVez.get(), "fase vazia: a vez do orcamento e fechada antes da barreira, em todo tick");
        v.igual(2 * n, jogo.marcas.size(), "fase vazia: a marca do vigia e posta e tirada em todo tick");
        v.sim(String.valueOf(jogo.marcas.get(0)).startsWith("fase paralela, 0 lote") && "(null)".equals(jogo.marcas.get(1)),
                "fase vazia: a marca e 'fase paralela, N lotes' e depois null (" + jogo.marcas.get(0) + ")");
        v.sim(jogo.marcas.get(0) instanceof FaseParalela.NaBarreira, "a marca do vigia e um objeto de classe propria (o relatorio do vigia mostra a classe: "
                + jogo.marcas.get(0).getClass().getName() + ")");
        v.igual(Guardas.FECHADA, Guardas.fase, "fase vazia: Guardas.fase FECHADA depois da fase");
        v.igual(3, b.threads(), "as threads de regiao sao as do config");
        v.sim(b.thread(0).getName().equals("Hoshiestar Regiao #1") && b.thread(0).isDaemon(), "thread de regiao: nome 'Hoshiestar Regiao #1' e daemon");
        fim();
    }

    /** Cada tile exatamente uma vez por tick, em ordem dentro do lote, numa thread de regiao; uma thread por lote. */
    static void cadaLoteUmaVez(int threads) {
        novo(threads, FATIA);
        final int regioes = 6, porLote = 5, ticks = COMPLETO ? 20000 : 600;
        List<List<T>> todos = new ArrayList<List<T>>();
        for (int r = 0; r < regioes; r++) {
            List<T> ts = tiles(r, porLote);
            for (T t : ts) {
                t.acao = girar(200 + 150 * r);
            }
            todos.add(ts);
        }
        int foraDeRegiao = 0, incompletos = 0;
        for (int k = 0; k < ticks; k++) {
            List<Lote> ls = new ArrayList<Lote>();
            for (List<T> ts : todos) {
                ls.add(lote(ts));
            }
            tick(ls);
            for (Andamento a : ultimo.andamentos) {
                if (a.fecho() == null || a.fecho().fim != Andamento.Fim.COMPLETO || a.fecho().feitos != porLote) {
                    incompletos++;
                }
            }
            for (List<T> ts : todos) {
                for (T t : ts) {
                    if (!(t.ticouEm instanceof ThreadRegiao)) {
                        foraDeRegiao++;
                    }
                }
            }
        }
        int errados = 0;
        for (List<T> ts : todos) {
            for (T t : ts) {
                if (t.ticks.get() != ticks) {
                    errados++;
                }
            }
        }
        v.igual(0, errados, threads + " thread(s): cada tile ticou exatamente uma vez por tick (" + ticks + " ticks)");
        v.igual(0, incompletos, threads + " thread(s): todo lote fechou COMPLETO; a fase so terminou com todos");
        v.igual(0, foraDeRegiao, threads + " thread(s): todo tile ticou numa thread de regiao (a thread do servidor nao pega lote)");
        v.igual(0, DOIS_NO_LOTE.get(), threads + " thread(s): nunca duas threads no mesmo lote");
        v.igual(0, jogo.entregasForaDoServidor.get(), threads + " thread(s): o tempo dos lotes e entregue so pela thread do servidor");
        int entregas = 0;
        for (int r = 0; r < regioes; r++) {
            entregas += jogo.entregas.get(r);
        }
        v.igual(regioes * ticks, entregas, threads + " thread(s): o tempo de cada lote entregue uma vez por tick");
        v.igual(0L, fp.barreira().pedidos(), threads + " thread(s): nenhum pedido delegado");
        // ordem interna: um tick com a ordem anotada
        anotarOrdem = true;
        List<Lote> ls = new ArrayList<Lote>();
        for (List<T> ts : todos) {
            ls.add(lote(ts));
        }
        tick(ls);
        anotarOrdem = false;
        boolean ordemOk = true;
        int[] prox = new int[regioes];
        synchronized (ORDEM) {
            for (String s : ORDEM) {
                String[] p = s.split("/");
                int r = Integer.parseInt(p[0]), n = Integer.parseInt(p[1]);
                ordemOk &= n == prox[r]++;
            }
        }
        v.sim(ordemOk && ORDEM.size() == regioes * porLote, threads + " thread(s): dentro de cada lote os tiles ticam na ordem do laco");
        fim();
    }

    /** Uma thread so: os lotes sao pegos do mais caro para o mais barato (custo do orcamento); empate pela chave. */
    static void ordemPeloCusto() {
        novo(1, FATIA);
        long[] custos = {5, 50, 20, 50};
        List<Lote> ls = new ArrayList<Lote>();
        for (int r = 0; r < custos.length; r++) {
            Lote l = lote(tiles(r, 1));
            l.orcamento(custos[r], 0L);
            ls.add(l);
        }
        anotarOrdem = true;
        tick(ls);
        anotarOrdem = false;
        v.igual("[1/0, 3/0, 2/0, 0/0]", ORDEM.toString(), "ordem de pega: custo maior primeiro, empate pela chave menor");
        fim();
    }

    /** Operacao adiada vai para o lote da PROPRIA thread (nunca um lote compartilhado) e a juncao aplica na thread do servidor. */
    static void adiadosPorThread() {
        novo(3, FATIA);
        final int regioes = 5, porLote = 4, ticks = COMPLETO ? 20000 : 1500;
        final List<String> aplicados = Collections.synchronizedList(new ArrayList<String>());
        List<List<T>> todos = new ArrayList<List<T>>();
        for (int r = 0; r < regioes; r++) {
            List<T> ts = tiles(r, porLote);
            for (final T t : ts) {
                t.acao = new Acao() {
                    @Override
                    public void rodar(T x) {
                        gastar(x.n, 100);
                        adiar(x.regiao, aplicados, x.regiao + "/" + x.n);
                    }
                };
            }
            todos.add(ts);
        }
        int trocados = 0, foraDeOrdem = 0, total = 0, naoAplicados = 0;
        for (int k = 0; k < ticks; k++) {
            List<Lote> ls = new ArrayList<Lote>();
            for (List<T> ts : todos) {
                ls.add(lote(ts));
            }
            aplicados.clear();
            tick(ls);
            for (Lote l : ls) {
                int i = 0;
                for (Adiado a : l.adiados()) {
                    String[] p = a.descrever().split("/");
                    if (Integer.parseInt(p[0]) != l.regiao) {
                        trocados++;
                    }
                    if (Integer.parseInt(p[1]) != i++) {
                        foraDeOrdem++;
                    }
                }
                total += l.adiados().size();
                naoAplicados += l.adiados().size() - l.aplicados();
            }
            if (aplicados.size() != regioes * porLote) {
                naoAplicados += 1000;
            }
            for (String s : aplicados) {
                if (s.contains("FORA") || s.contains("direto")) {
                    trocados += 1000;
                }
            }
        }
        v.igual(regioes * porLote * ticks, total, "adiados: um por tile por tick, todos anotados em algum lote");
        v.igual(0, trocados, "adiados: cada operacao foi anotada no lote da regiao do tile que a fez (contexto por thread) e aplicada pela thread do servidor");
        v.igual(0, foraDeOrdem, "adiados: dentro do lote, na ordem dos tiles");
        v.igual(0, naoAplicados, "adiados: a juncao aplicou todos, uma vez");
        v.igual((long) regioes * porLote * (ticks), fp.adiadosNaFase(), "adiados: contados pela fase");
        v.igual(0L, fp.barreira().pedidos(), "adiados: nenhum pedido delegado (adiar nao e violacao)");
        fim();
    }

    /** Leitura no dono nunca e delegada, mesmo com varias threads (o cache de regiao e por lote); fora do dono, 1 a cada N. */
    static void leituras() throws Throwable {
        novo(4, FATIA);
        final int regioes = 4, ticks = COMPLETO ? 20000 : 1500;
        final AtomicInteger delegadas = new AtomicInteger();
        List<List<T>> todos = new ArrayList<List<T>>();
        for (int r = 0; r < regioes; r++) {
            List<T> ts = tiles(r, 3);
            for (T t : ts) {
                t.acao = new Acao() {
                    @Override
                    public void rodar(T x) {
                        for (int i = 0; i < 60; i++) {
                            // duas secoes da MESMA regiao nao existem aqui; alterna a posicao dentro da secao do dono
                            if (fp.leituraForaDoDono(Guardas.Op.LER_BLOCO, MUNDO, x(x.regiao) + (i & 63), 8)) {
                                delegadas.incrementAndGet();
                            }
                        }
                    }
                };
            }
            todos.add(ts);
        }
        todas = true;
        for (int k = 0; k < ticks; k++) {
            List<Lote> ls = new ArrayList<Lote>();
            for (List<T> ts : todos) {
                ls.add(lote(ts));
            }
            tick(ls);
        }
        v.igual(0, delegadas.get(), "leituras no proprio dono, 4 threads em 4 regioes: nenhuma tratada como fora do dono (cache de regiao por lote)");
        v.igual((long) regioes * 3 * 60 * ticks, fp.leiturasConferidas(), "leituras: em teste, todas conferidas");
        // fora do dono, com amostra 64: 1 a cada 64 leituras do lote; amostra 0: nenhuma
        final AtomicInteger fora = new AtomicInteger();
        final List<T> um = tiles(1, 1);
        um.get(0).acao = new Acao() {
            @Override
            public void rodar(T x) {
                for (int i = 0; i < 640; i++) {
                    if (fp.leituraForaDoDono(Guardas.Op.LER_BLOCO, MUNDO, x(2), 8)) {
                        fora.incrementAndGet();
                    }
                }
            }
        };
        todas = false;
        amostra = 64;
        tick(Collections.singletonList(lote(um)));
        v.igual(10, fora.get(), "leitura fora do dono com leitura_amostra 64: 1 a cada 64 (10 em 640)");
        fora.set(0);
        amostra = 0;
        tick(Collections.singletonList(lote(um)));
        v.igual(0, fora.get(), "leitura_amostra 0: nenhuma leitura conferida");
        fora.set(0);
        todas = true;
        tick(Collections.singletonList(lote(um)));
        v.igual(640, fora.get(), "em teste (todas as leituras): toda leitura fora do dono e vista");
        // outro mundo: fora do dono
        um.get(0).acao = new Acao() {
            @Override
            public void rodar(T x) {
                if (fp.leituraForaDoDono(Guardas.Op.LER_TILE, new Object(), x(1), 8)) {
                    fora.incrementAndGet();
                }
            }
        };
        fora.set(0);
        tick(Collections.singletonList(lote(um)));
        v.igual(1, fora.get(), "leitura em outro mundo: fora do dono");
        v.sim(!fp.leituraForaDoDono(Guardas.Op.LER_BLOCO, MUNDO, x(2), 8), "leitura vinda de thread que nao e de regiao: nunca delegada");
        amostra = 0;
        fim();
    }

    /** Excecao num tile: o resto do lote nao roda, nenhum lote novo comeca (rodam em serie na juncao), a falha chega a politica. */
    static void erroNoTile() {
        novo(1, FATIA);
        List<T> a = tiles(1, 4), b = tiles(2, 3), c = tiles(3, 3);
        final IllegalStateException bum = new IllegalStateException("tile 1/1 lancou");
        a.get(1).acao = new Acao() {
            @Override
            public void rodar(T t) {
                throw bum;
            }
        };
        Lote la = lote(a), lb = lote(b), lc = lote(c);
        la.orcamento(100, 0); // pego primeiro
        tick(java.util.Arrays.asList(la, lb, lc));
        Andamento.Fecho fa = andamentoDe(1).fecho();
        v.sim(fa.fim == Andamento.Fim.ERRO && fa.feitos == 1 && fa.erro == bum, "erro: o lote fecha como ERRO, com a excecao do tile (" + fa + ")");
        v.sim(a.get(0).ticks.get() == 1 && a.get(1).ticks.get() == 1 && a.get(2).ticks.get() == 0 && a.get(3).ticks.get() == 0,
                "erro: o resto do lote nao roda (secao 9)");
        v.sim(andamentoDe(2).fecho().fim == Andamento.Fim.SOBROU && andamentoDe(3).fecho().fim == Andamento.Fim.SOBROU,
                "erro: nenhum lote novo comeca depois do erro");
        boolean serie = true;
        for (T t : b) {
            serie &= t.ticks.get() == 1 && t.ticouEm == jogo.servidor;
        }
        for (T t : c) {
            serie &= t.ticks.get() == 1 && t.ticouEm == jogo.servidor;
        }
        v.sim(serie, "erro: os lotes que sobraram rodam em serie na juncao, na thread do servidor, uma vez");
        v.sim(juncao.falhas.size() == 1 && juncao.falhas.get(0).erro == bum, "erro: a juncao registra a falha (" + juncao.falhas + ")");
        v.igual(Juncao.Acao.PARAR, Juncao.decidir(juncao, ultimo.violou(), false, "parar", "parar"), "erro com ao_falhar: parar");
        v.igual(Juncao.Acao.REBAIXAR, Juncao.decidir(juncao, ultimo.violou(), false, "rebaixar", "parar"), "erro com ao_falhar: rebaixar");
        v.sim(tick(new ArrayList<Lote>()), "erro de tile nao quebra a barreira: a fase seguinte abre");
        fim();
    }

    /** Um tile que dorme mais que a fatia: um despejo por fatia vencida, ninguem e interrompido, e o sinal sobe. */
    static void dorme() {
        novo(2, FATIA);
        final long ms = COMPLETO ? 20000L : 360L;
        List<T> a = tiles(1, 2), b = tiles(2, 2);
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) throws InterruptedException {
                Thread.sleep(ms); // se alguem interromper, a excecao sobe e o lote fecha como ERRO
                t.interrompidaDepois = Thread.currentThread().isInterrupted();
            }
        };
        long t0 = System.nanoTime();
        tick(java.util.Arrays.asList(lote(a), lote(b)));
        long durou = (System.nanoTime() - t0) / MS;
        int esperados = (int) (ms * MS / FATIA);
        v.sim(durou >= ms, "dorme: a fase so termina quando o tile acorda (" + durou + " ms)");
        v.sim(ultimo.despejos >= esperados - 1 && ultimo.despejos <= esperados + 1, "dorme: um despejo por fatia vencida (" + ultimo.despejos
                + ", esperados ~" + esperados + ")");
        v.sim(jogo.conta("barreira: fase") == ultimo.despejos && jogo.conta("tile 1/0") >= ultimo.despejos,
                "dorme: cada despejo vai ao log com o tile da vez do trabalhador atrasado");
        v.sim(andamentoDe(1).fecho().fim == Andamento.Fim.COMPLETO && !a.get(0).interrompidaDepois, "dorme: ninguem foi interrompido; o lote terminou COMPLETO");
        v.sim(String.valueOf(fp.tirarSinal()).contains("espera da barreira acima do aviso"), "dorme: a espera acima do aviso vira sinal (a dimensao vai para sombra)");
        v.sim(fp.tirarSinal() == null, "o sinal e tirado uma vez");
        fim();
    }

    /** O pedido delegado: a operacao roda na thread do servidor (a principal), sozinha, e suja o lote da regiao alvo. */
    static void pedidoNoServidor() throws Throwable {
        novo(3, FATIA);
        final int ticks = COMPLETO ? 3000 : 150;
        int ruins = 0, sujos = 0;
        for (int k = 0; k < ticks; k++) {
            List<T> a = tiles(1, 4), b = tiles(2, 40), c = tiles(3, 40);
            for (T t : b) {
                t.acao = girar(3000);
            }
            for (T t : c) {
                t.acao = girar(3000);
            }
            final AtomicInteger devolvido = new AtomicInteger(-1);
            a.get(2).acao = new Acao() {
                @Override
                public void rodar(T t) throws Throwable {
                    gastar(7, 2000);
                    devolvido.set(escrever(2, 5));
                }
            };
            int antes = BLOCOS.get(2);
            Lote la = lote(a), lb = lote(b), lc = lote(c);
            tick(java.util.Arrays.asList(la, lb, lc));
            if (devolvido.get() != antes + 5 || ultimo.pedidos.size() != 1) {
                ruins++;
                continue;
            }
            Pedido p = ultimo.pedidos.get(0);
            FaseParalela.Delegada<?> d = (FaseParalela.Delegada<?>) p.op;
            if (d.op != Guardas.Op.ESCREVER_BLOCO || d.regiaoDoLote != 1 || d.regiaoAlvo != 2 || !d.primaria
                    || !jogo.servidor.getName().equals(d.rodouEm) || p.pilha.length == 0 || !p.descricao.equals("tile 1/2")) {
                ruins++;
            }
            for (List<T> ts : java.util.Arrays.asList(a, b, c)) {
                for (T t : ts) {
                    if (t.ticks.get() != 1) {
                        ruins++;
                    }
                }
            }
            Andamento ab = andamentoDe(2);
            if (ab.sujo()) {
                sujos++;
                if (ab.fecho().fim == Andamento.Fim.COMPLETO && ab.fecho().feitos != 40) {
                    ruins++;
                }
            } else {
                ruins++;
            }
            if (andamentoDe(1).fecho().fim != Andamento.Fim.COMPLETO) {
                ruins++;
            }
        }
        v.igual(0, ruins, "pedido: o valor voltou para quem pediu, um pedido por tick com as duas regioes, a pilha e o tile da vez; a operacao"
                + " rodou na thread do servidor (isPrimaryThread verdadeiro); cada tile ticou uma vez (o resto do lote sujo, em serie na juncao)");
        v.igual(ticks, sujos, "pedido: a escrita delegada na regiao 2 sujou o lote dela em todo tick");
        v.igual(0, JUNTOS.get(), "pedido: a operacao nunca rodou junto com outro trabalhador dentro de um tile");
        v.igual(0, FORA_DO_SERVIDOR.get(), "pedido: a operacao nunca rodou numa thread de regiao");
        v.igual((long) ticks, Guardas.contagem(Guardas.Op.ESCREVER_BLOCO, Guardas.Res.VIOLACAO), "pedido: uma violacao contada por pedido");
        v.igual((long) ticks, fp.barreira().pedidos(), "pedido: um pedido por tick na barreira");
        v.igual(Juncao.Acao.PARAR, Juncao.decidir(juncao, ultimo.violou(), false, "parar", "parar"), "pedido delegado e violacao: ao_violar: parar");
        v.igual(Juncao.Acao.REBAIXAR, Juncao.decidir(juncao, ultimo.violou(), false, "parar", "rebaixar"), "pedido delegado com ao_violar: rebaixar");
        fim();
    }

    /** O que a operacao lancar volta para a thread de regiao, o mesmo objeto, e vira erro do tile. */
    static void pedidoComExcecao() {
        novo(2, FATIA);
        final IllegalArgumentException bum = new IllegalArgumentException("o metodo original lancou");
        final AtomicReference<Throwable> visto = new AtomicReference<Throwable>();
        List<T> a = tiles(1, 2);
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) throws Throwable {
                try {
                    semPosicao(Guardas.Op.EVENTO_FORGE, new Operacao<Void>() {
                        @Override
                        public Void rodar() {
                            throw bum;
                        }
                    });
                } catch (Throwable x) {
                    visto.set(x);
                    throw x;
                }
            }
        };
        tick(Collections.singletonList(lote(a)));
        v.sim(visto.get() == bum, "excecao da operacao: volta para quem pediu, o mesmo objeto (" + visto.get() + ")");
        v.sim(andamentoDe(1).fecho().fim == Andamento.Fim.ERRO && andamentoDe(1).fecho().erro == bum, "excecao da operacao: o tile lancou; o lote fecha como ERRO");
        fim();
    }

    /** Dois pedidos ao mesmo tempo: um por vez, o do lote de menor chave primeiro. */
    static void doisPedidos() throws Throwable {
        novo(3, FATIA);
        final int voltas = COMPLETO ? 2000 : 100;
        int foraDeOrdem = 0;
        for (int k = 0; k < voltas; k++) {
            final CountDownLatch dentro = new CountDownLatch(3);
            final List<Integer> ordem = Collections.synchronizedList(new ArrayList<Integer>());
            List<Lote> ls = new ArrayList<Lote>();
            for (final int r : new int[] {5, 3, 4}) {
                List<T> ts = tiles(r, 2);
                ts.get(0).acao = new Acao() {
                    @Override
                    public void rodar(T t) throws Throwable {
                        dentro.countDown();
                        aguardar(dentro); // os tres dentro de um tile antes de qualquer pedido
                        semPosicao(Guardas.Op.SALVAR, new Operacao<Void>() {
                            @Override
                            public Void rodar() {
                                if (ATIVOS.get() != 0) {
                                    JUNTOS.incrementAndGet();
                                }
                                ordem.add(r);
                                dormir(2);
                                return null;
                            }
                        });
                    }
                };
                ls.add(lote(ts));
            }
            tick(ls);
            if (!ordem.toString().equals("[3, 4, 5]")) {
                foraDeOrdem++;
            }
        }
        v.igual(0, foraDeOrdem, "dois (tres) pedidos juntos: atendidos um por vez, o do lote de menor chave primeiro");
        v.igual(0, JUNTOS.get(), "pedidos juntos: nenhuma operacao rodou com um trabalhador dentro de um tile");
        fim();
    }

    /** Guardas aninhadas: dentro da operacao, na thread do servidor, toda guarda passa direto e a violacao conta uma vez. */
    static void aninhado() {
        novo(2, FATIA);
        final AtomicInteger dentro = new AtomicInteger();
        List<T> a = tiles(1, 1);
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) throws Throwable {
                semPosicao(Guardas.Op.CARGA_CHUNK, new Operacao<Void>() {
                    @Override
                    public Void rodar() throws Throwable {
                        // a carga de um chunk passa por varias guardas, umas dentro das outras
                        escrever(2, 1);
                        escrever(3, 1);
                        semPosicao(Guardas.Op.EVENTO_FORGE, new Operacao<Void>() {
                            @Override
                            public Void rodar() {
                                dentro.incrementAndGet();
                                return null;
                            }
                        });
                        dentro.incrementAndGet();
                        return null;
                    }
                });
            }
        };
        tick(Collections.singletonList(lote(a)));
        v.igual(2, dentro.get(), "aninhado: as operacoes de dentro rodaram direto, na mesma chamada");
        v.sim(BLOCOS.get(2) == 1 && BLOCOS.get(3) == 1, "aninhado: as escritas de dentro foram feitas");
        v.igual(1, ultimo.pedidos.size(), "aninhado: um pedido so (a violacao conta uma vez por pedido)");
        v.igual(1L, Guardas.total(Guardas.Res.VIOLACAO), "aninhado: uma violacao contada");
        v.igual(0, FORA_DO_SERVIDOR.get(), "aninhado: tudo rodou na thread do servidor");
        fim();
    }

    /** Nenhum prazo libera a operacao: quem pediu espera a operacao inteira, com um aviso por fatia. */
    static void esperaLonga() {
        novo(2, FATIA);
        final long ms = COMPLETO ? 12000L : 250L;
        final AtomicLong fimDaOp = new AtomicLong(), voltou = new AtomicLong();
        final AtomicInteger rodou = new AtomicInteger();
        List<T> a = tiles(1, 1), b = tiles(2, 5);
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) throws Throwable {
                semPosicao(Guardas.Op.SALVAR, new Operacao<Void>() {
                    @Override
                    public Void rodar() {
                        rodou.incrementAndGet();
                        dormir(ms);
                        fimDaOp.set(System.nanoTime());
                        return null;
                    }
                });
                voltou.set(System.nanoTime());
            }
        };
        tick(java.util.Arrays.asList(lote(a), lote(b)));
        v.igual(1, rodou.get(), "espera longa: a operacao rodou uma vez");
        v.sim(fimDaOp.get() != 0 && voltou.get() - fimDaOp.get() >= 0, "espera longa: quem pediu so voltou depois de a operacao terminar");
        v.sim(jogo.conta("nenhum prazo libera a operacao") >= (int) (ms * MS / FATIA) - 1, "espera longa: um aviso por fatia, com a pilha da thread do servidor ("
                + jogo.conta("nenhum prazo libera a operacao") + ")");
        fim();
    }

    /** Operacao sem posicao (evento, salvamento): o codigo de terceiros pode escrever em qualquer regiao; suja todos os outros lotes. */
    static void semPosicaoSujaTodos() {
        novo(3, FATIA);
        List<T> a = tiles(1, 2), b = tiles(2, 30), c = tiles(3, 30);
        for (T t : b) {
            t.acao = girar(20000);
        }
        for (T t : c) {
            t.acao = girar(20000);
        }
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) throws Throwable {
                gastar(1, 20000);
                semPosicao(Guardas.Op.EVENTO_BUKKIT, new Operacao<Void>() {
                    @Override
                    public Void rodar() {
                        return null;
                    }
                });
            }
        };
        tick(java.util.Arrays.asList(lote(a), lote(b), lote(c)));
        v.sim(andamentoDe(2).sujo() && andamentoDe(3).sujo() && !andamentoDe(1).sujo(), "pedido sem posicao: suja todos os lotes menos o de quem pediu");
        long[] sujou = ultimo.pedidos.get(0).sujou();
        java.util.Arrays.sort(sujou);
        v.igual("[2, 3]", java.util.Arrays.toString(sujou), "pedido sem posicao: as chaves sujas sao as dos outros lotes da fase");
        int errados = 0;
        for (List<T> ts : java.util.Arrays.asList(a, b, c)) {
            for (T t : ts) {
                if (t.ticks.get() != 1) {
                    errados++;
                }
            }
        }
        v.igual(0, errados, "pedido sem posicao: cada tile ticou uma vez (o resto dos lotes sujos, em serie na juncao)");
        fim();
    }

    /** A thread de regiao nao segura monitor nenhum quando entrega o pedido (conferido pelo ThreadMXBean, de dentro da operacao). */
    static void semMonitorAoPedir() {
        novo(2, FATIA);
        final AtomicInteger monitores = new AtomicInteger(-1);
        List<T> a = tiles(1, 1);
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) throws Throwable {
                final long id = Thread.currentThread().getId();
                semPosicao(Guardas.Op.EVENTO_BUKKIT, new Operacao<Void>() {
                    @Override
                    public Void rodar() {
                        ThreadInfo[] ti = ManagementFactory.getThreadMXBean().getThreadInfo(new long[] {id}, true, true);
                        monitores.set(ti[0] == null ? -2 : ti[0].getLockedMonitors().length + ti[0].getLockedSynchronizers().length);
                        return null;
                    }
                });
            }
        };
        tick(Collections.singletonList(lote(a)));
        v.igual(1, ultimo.pedidos.size(), "o evento com ouvinte virou pedido delegado (senao o caso nao prova nada)");
        v.igual(0, monitores.get(), "quem pede nao segura monitor nem trava enquanto espera a thread do servidor");
        fim();
    }

    /** Thread estranha numa guarda de escrita com a fase rodando: espera a barreira e so entao passa. */
    static void portao() throws Throwable {
        novo(2, FATIA);
        final CountDownLatch dentro = new CountDownLatch(1), soltar = new CountDownLatch(1);
        final AtomicInteger passou = new AtomicInteger(), ativosNaPassagem = new AtomicInteger(-1), faseNaPassagem = new AtomicInteger(-1);
        final AtomicInteger passouCedo = new AtomicInteger(-1);
        List<T> a = tiles(1, 3);
        a.get(1).acao = new Acao() {
            @Override
            public void rodar(T t) {
                dentro.countDown();
                aguardar(soltar);
            }
        };
        Thread estranha = solta("tarefa assincrona de plugin", new Runnable() {
            @Override
            public void run() {
                aguardar(dentro);
                try {
                    escrever(1, 100); // guarda: thread estranha -> portao
                    ativosNaPassagem.set(ATIVOS.get());
                    faseNaPassagem.set(Guardas.fase);
                    passou.incrementAndGet();
                } catch (Throwable t) {
                    passou.set(-1);
                }
            }
        });
        solta("solta o tile", new Runnable() {
            @Override
            public void run() {
                aguardar(dentro);
                esperar(() -> fp.barreira().esperandoNoPortao() == 1, 5000L);
                dormir(150);
                passouCedo.set(passou.get());
                soltar.countDown();
            }
        });
        tick(Collections.singletonList(lote(a)));
        estranha.join(5000);
        v.igual(0, passouCedo.get(), "portao: com a fase rodando a thread estranha NAO passa (150 ms depois de chegar ao portao)");
        v.igual(1, passou.get(), "portao: a thread estranha passa depois da barreira");
        v.sim(ativosNaPassagem.get() == 0, "portao: quando ela escreve, nenhum trabalhador esta dentro de um tile");
        v.igual(100, BLOCOS.get(1), "portao: a escrita dela foi feita, uma vez");
        v.igual(1L, fp.esperasNoPortao(), "portao: uma espera contada");
        v.igual(1L, Guardas.contagem(Guardas.Op.ESCREVER_BLOCO, Guardas.Res.PORTAO), "portao: contado na guarda da operacao");
        v.igual(1, jogo.conta("chegou a guarda de"), "portao: a primeira espera vai ao log com a pilha");
        // leitura e evento de thread estranha nao passam pelo portao
        v.igual(FaseParalela.PASSA, fp.guarda(Guardas.Op.EVENTO_BUKKIT, null, false, 0, 0, true), "fora da fase: guarda passa");
        fim();
    }

    /**
     * A excecao do monitor: a thread estranha segura o monitor do gerenciador de plugins e espera no portao; um
     * trabalhador pede uma operacao. Como TODO pedido declara esse monitor, a thread estranha passa (com os trabalhadores
     * parados), solta o monitor, e so entao a operacao roda. Sem o monitor declarado, isto e um travamento.
     */
    static void portaoComMonitor() throws Throwable {
        novo(2, FATIA);
        final CountDownLatch dentro = new CountDownLatch(1), noPortao = new CountDownLatch(1);
        final List<String> ordem = Collections.synchronizedList(new ArrayList<String>());
        final AtomicInteger ativosNaEscrita = new AtomicInteger(-1);
        List<T> a = tiles(1, 2), b = tiles(2, 2);
        for (T t : b) {
            t.acao = girar(2000);
        }
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) throws Throwable {
                dentro.countDown();
                aguardar(noPortao);
                semPosicao(Guardas.Op.EVENTO_BUKKIT, new Operacao<Void>() {
                    @Override
                    public Void rodar() {
                        ordem.add("operacao (segura o monitor: " + Thread.holdsLock(jogo.monitor) + ")");
                        return null;
                    }
                });
            }
        };
        Thread estranha = solta("tarefa assincrona com o monitor", new Runnable() {
            @Override
            public void run() {
                aguardar(dentro);
                synchronized (jogo.monitor) {
                    try {
                        semPosicao(Guardas.Op.SALVAR, new Operacao<Void>() {
                            @Override
                            public Void rodar() {
                                ativosNaEscrita.set(ATIVOS.get());
                                ordem.add("thread estranha (fase " + Guardas.fase + ")");
                                dormir(30);
                                return null;
                            }
                        });
                    } catch (Throwable t) {
                        ordem.add("erro " + t);
                    }
                    ordem.add("thread estranha solta o monitor");
                }
            }
        });
        solta("avisa", new Runnable() {
            @Override
            public void run() {
                aguardar(dentro);
                esperar(() -> fp.barreira().esperandoNoPortao() == 1, 5000L);
                noPortao.countDown();
            }
        });
        tick(java.util.Arrays.asList(lote(a), lote(b)));
        estranha.join(5000);
        v.igual("[thread estranha (fase " + Guardas.RODANDO + "), thread estranha solta o monitor, operacao (segura o monitor: true)]", ordem.toString(),
                "monitor: a thread estranha passa com a fase rodando, solta o monitor, e so depois a operacao roda (dentro do monitor)");
        v.igual(0, ativosNaEscrita.get(), "monitor: a thread estranha escreve com todos os trabalhadores parados");
        v.igual(1L, fp.barreira().passagensPeloMonitor(), "monitor: uma passagem pela excecao do monitor");
        v.sim(fp.monitor() == jogo.monitor, "o monitor declarado e o do gerenciador de plugins do jogo");
        fim();
    }

    /** Sem o monitor do gerenciador de plugins (ou com ele trocado) a fase nao abre: nenhum pedido nem portao sem monitor. */
    static void monitorAusente() {
        novo(2, FATIA);
        jogo.monitorDaVez = null;
        List<T> a = tiles(1, 1);
        v.sim(!tick(Collections.singletonList(lote(a))), "sem monitor: a fase nao abre");
        v.sim(fp.motivo() != null && fp.motivo().contains("monitor"), "sem monitor: o motivo diz (" + fp.motivo() + ")");
        v.sim(fp.barreira() == null && a.get(0).ticks.get() == 0, "sem monitor: nenhuma barreira e criada e nenhum tile roda");
        jogo.monitorDaVez = jogo.monitor;
        v.sim(tick(Collections.singletonList(lote(a))) && a.get(0).ticks.get() == 1, "com o monitor de volta: a fase abre e o tile roda");
        v.sim(fp.monitor() == jogo.monitor, "o monitor da fase e o que o jogo entregou");
        jogo.monitorDaVez = new Object();
        v.sim(!tick(Collections.singletonList(lote(a))) && String.valueOf(fp.motivo()).contains("trocado"), "monitor trocado depois da primeira fase: a fase nao abre mais ("
                + fp.motivo() + ")");
        v.igual(1, a.get(0).ticks.get(), "monitor trocado: nenhum tile roda na fase");
        jogo.monitorDaVez = jogo.monitor;
        fim();
    }

    /** Thread de E/S de chunks numa guarda com a fase rodando: nao espera no portao (a thread do servidor pode esperar por ela). */
    static void esDeChunks() throws Throwable {
        novo(2, FATIA);
        final CountDownLatch dentro = new CountDownLatch(1), soltar = new CountDownLatch(1);
        final AtomicInteger passou = new AtomicInteger();
        List<T> a = tiles(1, 1);
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) {
                dentro.countDown();
                aguardar(soltar);
            }
        };
        Thread es = solta(FaseParalela.PREFIXO_ES_DE_CHUNKS + "-1", new Runnable() {
            @Override
            public void run() {
                aguardar(dentro);
                try {
                    semPosicao(Guardas.Op.CARGA_CHUNK, new Operacao<Void>() {
                        @Override
                        public Void rodar() {
                            passou.set(Guardas.fase == Guardas.RODANDO ? 1 : 2);
                            return null;
                        }
                    });
                } catch (Throwable t) {
                    passou.set(-1);
                }
                soltar.countDown();
            }
        });
        tick(Collections.singletonList(lote(a)));
        es.join(5000);
        v.igual(1, passou.get(), "E/S de chunks: a thread passa pela guarda COM a fase rodando (nao espera no portao)");
        v.igual(1L, fp.esDeChunksNaGuarda(), "E/S de chunks: contada");
        v.igual(0L, fp.esperasNoPortao(), "E/S de chunks: nenhuma espera no portao");
        v.sim(String.valueOf(fp.tirarSinal()).contains("E/S de chunks"), "E/S de chunks: levanta sinal (a dimensao vai para sombra)");
        v.igual(1, jogo.conta("thread de E/S de chunks"), "E/S de chunks: a primeira vez vai ao log com a pilha");
        v.sim(FaseParalela.ehEsDeChunks(es) && !FaseParalela.ehEsDeChunks(Thread.currentThread()), "o criterio e o nome da thread do executor do Forge");
        fim();
    }

    /** Invariante da fase: mudou entre a publicacao e a barreira, sem pedido que explique = violacao. Com pedido, e a mesma violacao. */
    static void invariante() {
        novo(2, FATIA);
        List<T> a = tiles(1, 1);
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) {
                jogo.entidades.incrementAndGet(); // "lista de entidades" mudou sem passar por guarda
            }
        };
        tick(Collections.singletonList(lote(a)));
        v.sim(ultimo.invariantes.toString().contains("lista de entidades (tamanho)") && ultimo.violou() && ultimo.pedidos.isEmpty(),
                "invariante quebrado sem pedido: violacao (" + ultimo.invariantes + ")");
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) throws Throwable {
                semPosicao(Guardas.Op.ADD_TILES, new Operacao<Void>() {
                    @Override
                    public Void rodar() {
                        jogo.entidades.incrementAndGet();
                        return null;
                    }
                });
            }
        };
        tick(Collections.singletonList(lote(a)));
        v.sim(ultimo.invariantes.isEmpty() && ultimo.pedidos.size() == 1 && ultimo.violou(), "invariante mudado por um pedido delegado: conta como a mesma violacao, nao como duas");
        a.get(0).acao = null;
        tick(Collections.singletonList(lote(a)));
        v.sim(!ultimo.violou(), "tick limpo depois: nenhuma violacao");
        fim();
    }

    /** Lote que ja chega sujo (escrita em serie na regiao depois da classificacao) nao vai para as threads: roda inteiro na juncao. */
    static void sujoAntes() {
        novo(2, FATIA);
        List<T> a = tiles(1, 3), b = tiles(2, 3);
        Lote la = lote(a), lb = lote(b);
        la.sujar();
        tick(java.util.Arrays.asList(la, lb));
        boolean serie = true, regiao = true;
        for (T t : a) {
            serie &= t.ticks.get() == 1 && t.ticouEm == jogo.servidor;
        }
        for (T t : b) {
            regiao &= t.ticks.get() == 1 && t.ticouEm instanceof ThreadRegiao;
        }
        v.sim(serie, "lote sujo antes da fase: roda inteiro em serie, na thread do servidor, na juncao");
        v.sim(regiao, "lote limpo ao lado: roda numa thread de regiao");
        v.sim(andamentoDe(1).fecho().fim == Andamento.Fim.SUJO && andamentoDe(1).fecho().feitos == 0, "lote sujo: fechado como SUJO sem ter sido publicado");
        v.igual(1L, fp.barreira().lotes(), "so o lote limpo foi publicado");
        v.sim(jogo.marcas.contains("(null)") && String.valueOf(jogo.marcas.get(0)).equals("fase paralela, 1 lote(s)"),
                "a marca do vigia diz quantos lotes foram publicados (" + jogo.marcas.get(0) + ")");
        fim();
    }

    /** O tempo de cada lote, medido na thread de regiao, chega ao orcamento; a espera de teste e paga uma vez por lote, em paralelo. */
    static void tempoEEspera() {
        novo(3, FATIA);
        final long espera = 40L * MS;
        long melhor = Long.MAX_VALUE, menorTempo = Long.MAX_VALUE;
        boolean tempoOk = true;
        for (int k = 0; k < 5; k++) {
            List<Lote> ls = new ArrayList<Lote>();
            for (int r = 1; r <= 3; r++) {
                Lote l = lote(tiles(r, 3));
                l.orcamento(0L, espera);
                ls.add(l);
            }
            for (int r = 1; r <= 3; r++) {
                jogo.tempo.set(r, 0L);
            }
            tick(ls);
            melhor = Math.min(melhor, ultimo.nsBarreira);
            for (int r = 1; r <= 3; r++) {
                tempoOk &= jogo.tempo.get(r) >= espera && jogo.entregas.get(r) == k + 1;
                menorTempo = Math.min(menorTempo, jogo.tempo.get(r));
            }
        }
        v.sim(tempoOk, "tempo: cada regiao recebe o tempo do proprio lote (com a espera de teste de 40 ms dentro), uma entrega por lote por tick");
        v.sim(menorTempo < 2 * espera, "espera de teste: paga UMA vez por lote de 3 tiles (o menor tempo de lote visto foi " + menorTempo / MS
                + " ms; tres vezes seriam 120)");
        v.sim(melhor < 2 * espera + espera / 2, "espera de teste em paralelo: 3 lotes de 40 ms em 3 threads levam menos de 100 ms na barreira (melhor de 5: "
                + melhor / MS + " ms; em serie seriam 120)");
        // a espera tambem e paga se o lote roda em serie na juncao, e o tempo em serie fica no lote
        Lote l = lote(tiles(4, 2));
        l.orcamento(0L, espera);
        l.sujar();
        tick(Collections.singletonList(l));
        v.sim(l.nsSerie() >= espera, "lote em serie na juncao: a espera de teste e paga la e o tempo fica no lote (" + l.nsSerie() / MS + " ms)");
        fim();
    }

    /** Erro nosso antes de publicar (nada foi entregue as threads) e depois da barreira (o resultado volta assim mesmo). */
    static void errosNossos() {
        novo(2, FATIA);
        List<T> a = tiles(1, 2);
        jogo.vezLanca = true;
        Throwable saiu = null;
        Guardas.servidor = Thread.currentThread();
        v.sim(fp.abrir(MUNDO, REGIOES, 0, true), "abre");
        try {
            fp.rodar(Collections.singletonList(lote(a)), NREG);
        } catch (Throwable t) {
            saiu = t;
        } finally {
            fp.fechar();
        }
        v.sim(saiu instanceof IllegalStateException && !fp.publicouSemVoltar() && a.get(0).ticks.get() == 0,
                "erro antes de publicar: sobe, nenhum lote foi entregue as threads (quem chama pode rodar em serie)");
        v.igual(Guardas.FECHADA, Guardas.fase, "erro antes de publicar: a fase das guardas nao ficou RODANDO");
        jogo.vezLanca = false;
        v.sim(tick(Collections.singletonList(lote(a))) && a.get(0).ticks.get() == 1, "depois do erro, a fase seguinte abre e roda");
        // depois da barreira: a foto e a entrega de tempo lancam; o resultado volta com os fechos e os pedidos
        a.get(0).acao = new Acao() {
            @Override
            public void rodar(T t) throws Throwable {
                gastar(1, 20000);
                escrever(2, 1);
            }
        };
        v.sim(jogo.fotos.get() % 2 == 0, "(o jogo falso tirou as fotos aos pares: antes e depois)");
        jogo.fotoDepoisLanca = true;
        jogo.tempoLanca = true;
        boolean abriu = tick(Collections.singletonList(lote(a)));
        v.sim(abriu && ultimo.pedidos.size() == 1 && ultimo.andamentos.size() == 1 && andamentoDe(1).fecho() != null,
                "erro nosso depois da barreira: o resultado volta com o fecho e o pedido (a violacao nao some)");
        v.sim(ultimo.violou() && !ultimo.invariantes.isEmpty(), "erro na foto dos invariantes depois da barreira: conta como invariante quebrado (" + ultimo.invariantes + ")");
        jogo.fotoDepoisLanca = false;
        jogo.tempoLanca = false;
        fim();
    }

    /** stopServer na propria thread do servidor: nunca ha fase rodando; a fase esquecida em MONTANDO nao segura a parada. */
    static void pararNoServidor() {
        novo(3, FATIA);
        List<T> a = tiles(1, 2);
        tick(Collections.singletonList(lote(a)));
        Guardas.servidor = Thread.currentThread();
        v.sim(fp.abrir(MUNDO, REGIOES, 0, true), "abre (e o laco em serie 'lanca': a fase fica esquecida em MONTANDO)");
        // prazo zero: as threads de regiao ainda nao acabaram quando a chamada volta, mas nenhuma esta no meio de um tile
        // (aviso do passo 5, secao 8.6: quem nao parou no prazo SEM lote aberto nao e regiao suspeita)
        List<String> zero = fp.parar(0L);
        v.sim(zero.isEmpty(), "parada com prazo zero e threads ociosas: thread que nao acabou no prazo, sem lote aberto, NAO e regiao suspeita " + zero);
        long t0 = System.nanoTime();
        List<String> s = fp.parar(FaseParalela.PRAZO_DA_PARADA_NS);
        long durou = (System.nanoTime() - t0) / MS;
        v.sim(s.isEmpty() && durou < 2000, "parada com a fase em MONTANDO: volta logo (" + durou + " ms), sem regiao suspeita");
        v.sim(fp.barreira().encerrada() && fp.barreira().estado() == Fase.Estado.FECHADA, "parada: a fase esquecida foi descartada e a barreira encerrada");
        boolean vivas = false;
        for (int i = 0; i < 3; i++) {
            vivas |= fp.barreira().thread(i).isAlive();
        }
        v.sim(!vivas, "parada: as threads de regiao acabaram");
        v.sim(!tick(Collections.singletonList(lote(a))) && fp.motivo() != null, "depois da parada nenhuma fase abre (" + fp.motivo() + ")");
        v.sim(String.valueOf(FaseParalela.ultimaParada).contains("sem fase rodando"), "o estado guarda o que a parada achou (" + FaseParalela.ultimaParada + ")");
        v.sim(fp.parar(SEG).isEmpty(), "parar de novo: nada a fazer");
        v.sim(new FaseParalela(jogo, 2, FATIA).parar(SEG).isEmpty(), "parar sem nenhuma fase criada: nada a fazer");
    }

    /** stopServer vindo de outra thread com a fase rodando: fase abortada, ninguem pega outro tile, todos param no prazo. */
    static void pararDeFora() throws Throwable {
        novo(3, FATIA);
        final List<String> aplicados = Collections.synchronizedList(new ArrayList<String>());
        final CountDownLatch dentro = new CountDownLatch(1);
        List<List<T>> todos = new ArrayList<List<T>>();
        List<Lote> ls = new ArrayList<Lote>();
        for (int r = 1; r <= 5; r++) {
            List<T> ts = tiles(r, 400);
            for (T t : ts) {
                t.acao = new Acao() {
                    @Override
                    public void rodar(T x) {
                        dentro.countDown();
                        dormir(1); // 400 tiles de 1 ms por lote: a parada chega com a fase no meio, em qualquer maquina
                        adiar(x.regiao, aplicados, x.regiao + "/" + x.n);
                    }
                };
            }
            todos.add(ts);
            ls.add(lote(ts));
        }
        final AtomicReference<List<String>> suspeitas = new AtomicReference<List<String>>();
        final AtomicLong durou = new AtomicLong();
        final AtomicInteger portaoDepois = new AtomicInteger(-1);
        Thread gancho = solta("gancho de desligamento", new Runnable() {
            @Override
            public void run() {
                aguardar(dentro);
                dormir(20);
                long t0 = System.nanoTime();
                suspeitas.set(fp.parar(FaseParalela.PRAZO_DA_PARADA_NS));
                durou.set((System.nanoTime() - t0) / MS);
                // o stopServer segue e salva: a guarda de salvamento desta thread nao pode ficar presa no portao
                portaoDepois.set(fp.guarda(Guardas.Op.SALVAR, null, false, 0, 0, false));
            }
        });
        tick(ls);
        gancho.join(15000);
        v.sim(suspeitas.get() != null && suspeitas.get().isEmpty(), "parada de fora: todos os trabalhadores pararam; nenhuma regiao suspeita " + suspeitas.get());
        v.sim(durou.get() < 5000, "parada de fora: a chamada volta assim que o ultimo trabalhador sai do tile (" + durou.get() + " ms, prazo de 10 s)");
        v.igual(FaseParalela.PASSA, portaoDepois.get(), "parada de fora: o salvamento que vem depois passa pela guarda sem esperar");
        v.sim(ultimo.abortada, "parada de fora: a fase voltou marcada como abortada");
        int duas = 0, ticados = 0, total = 0, abortados = 0, emSerie = 0;
        for (List<T> ts : todos) {
            for (T t : ts) {
                total++;
                ticados += t.ticks.get();
                if (t.ticouEm == jogo.servidor) {
                    emSerie++;
                }
                if (t.ticks.get() > 1) {
                    duas++;
                }
            }
        }
        for (Andamento a : ultimo.andamentos) {
            if (a.fecho().fim == Andamento.Fim.ABORTADO || a.fecho().fim == Andamento.Fim.SOBROU) {
                abortados++;
            }
        }
        v.sim(duas == 0 && ticados < total, "parada de fora: ninguem pegou outro tile (" + ticados + " de " + total + " ticaram; nenhum duas vezes)");
        v.sim(abortados >= 3, "parada de fora: os lotes fecharam como ABORTADO (ou SOBROU, sem comecar) (" + abortados + " de 5)");
        v.igual(0, emSerie, "parada de fora: a juncao de uma fase abortada nao roda tile nenhum em serie (nem o lote que sobrou sem comecar)");
        v.igual(ticados, aplicados.size(), "parada de fora: os adiados de tudo o que rodou foram aplicados na juncao, uma vez");
        v.sim(!fp.abrir(MUNDO, REGIOES, 0, true), "parada de fora: nenhuma fase nova abre (" + fp.motivo() + ")");
        v.sim(jogo.conta("fase abortada") >= 1 && jogo.conta("Nenhuma regiao suspeita") == 1, "parada de fora: vai ao log, sem regiao suspeita");
        v.igual(Guardas.FECHADA, Guardas.fase, "parada de fora: a fase das guardas volta a FECHADA");
    }

    /**
     * Parada forcada com um trabalhador preso num tile: a chamada volta no prazo, o log lista SO a regiao dele como
     * suspeita (decisao 38d), e quem chamou segue para salvar. A thread do servidor continua na barreira.
     */
    static void pararComPreso() throws Throwable {
        novo(3, FATIA);
        final CountDownLatch dentro = new CountDownLatch(1), soltar = new CountDownLatch(1);
        List<T> a = tiles(4, 3), b = tiles(7, 200), c = tiles(9, 200);
        Acao lento = new Acao() {
            @Override
            public void rodar(T t) {
                dormir(1);
            }
        };
        for (T t : b) {
            t.acao = lento;
        }
        for (T t : c) {
            t.acao = lento;
        }
        a.get(1).acao = new Acao() {
            @Override
            public void rodar(T t) {
                dentro.countDown();
                aguardar(soltar); // preso em "codigo de jogo"
            }
        };
        final AtomicReference<List<String>> suspeitas = new AtomicReference<List<String>>();
        final AtomicLong durou = new AtomicLong();
        final AtomicInteger portaoDepois = new AtomicInteger(-1);
        final long prazo = 700L * MS;
        Thread gancho = solta("gancho de desligamento", new Runnable() {
            @Override
            public void run() {
                aguardar(dentro);
                long t0 = System.nanoTime();
                suspeitas.set(fp.parar(prazo));
                durou.set((System.nanoTime() - t0) / MS);
                portaoDepois.set(fp.guarda(Guardas.Op.SALVAR, null, false, 0, 0, false)); // o salvamento segue
                dormir(100);
                soltar.countDown(); // (o teste solta o tile para a JVM do teste poder seguir; no servidor a JVM sairia)
            }
        });
        tick(java.util.Arrays.asList(lote(a), lote(b), lote(c)));
        gancho.join(15000);
        List<String> s = suspeitas.get();
        v.sim(s != null && s.size() == 1 && s.get(0).contains("regiao 4") && s.get(0).contains("tile 4/1"),
                "parada com preso: so a regiao do trabalhador preso e suspeita, com o tile (" + s + ")");
        v.sim(durou.get() >= 600 && durou.get() < 4000, "parada com preso: a chamada volta no prazo (" + durou.get() + " ms para um prazo de 700)");
        v.igual(FaseParalela.PASSA, portaoDepois.get(), "parada com preso: o salvamento passa pela guarda (o portao abriu depois do prazo)");
        v.sim(jogo.conta("CONSERVACAO SUSPEITA so nestas regioes") == 1, "parada com preso: o log lista as regioes suspeitas");
        v.sim(String.valueOf(FaseParalela.ultimaParada).contains("1 regiao(oes) suspeita(s)"), "parada com preso: o estado guarda (" + FaseParalela.ultimaParada + ")");
        int duas = 0;
        for (List<T> ts : java.util.Arrays.asList(a, b, c)) {
            for (T t : ts) {
                if (t.ticks.get() > 1) {
                    duas++;
                }
            }
        }
        v.igual(0, duas, "parada com preso: nenhum tile ticou duas vezes");
        v.sim(a.get(2).ticks.get() == 0, "parada com preso: depois de solto, o trabalhador nao pega o tile seguinte (fase abortada)");
        v.igual(Guardas.FECHADA, Guardas.fase, "parada com preso: quando o tile solta, a barreira passa e a fase das guardas volta a FECHADA");
    }
}
