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
package hoshiestar.teste.porta21;

import hoshiestar.j21.porta.Contador;
import hoshiestar.j21.porta.Diario;
import hoshiestar.j21.porta.ErroAninhado;
import hoshiestar.j21.porta.Executa;
import hoshiestar.j21.porta.Modo;
import hoshiestar.j21.porta.Parametros;
import hoshiestar.j21.porta.PortaMundo;
import hoshiestar.j21.porta.Portas;
import hoshiestar.j21.porta.QuemEPadrao;
import hoshiestar.j21.porta.TravaPorMX;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * Bateria de estresse da porta (Degrau C, passo 4, parte B): mundo falso ({@link JogoFalso}), 10^6 pedidos no modo
 * completo (1 a 8 threads de fora), cada item da coluna de testes da linha "| 4 |" do docs/13 vira uma checagem.
 * Uso: {@code BateriaPorta [--rapido | --completo | --mutacao]} (padrao: rapido). {@code --mutacao} e a dose curta que o
 * mutacoes-porta.py usa. Saida 0 = passou; um cenario que trava e derrubado pelo vigia (saida 2, "TRAVOU").
 * O contrato do nucleo esta em servidor/src/docs/porta-nucleo.md; aqui so se testa, nada do nucleo e mexido.
 */
public final class BateriaPorta {

    private static final ThreadMXBean MX = ManagementFactory.getThreadMXBean();
    private static final String PRINC = "principal-bat";
    private static final int R = 3000;                     // chunks por rodada da carga grande
    private static final int PRIN = 1;
    private static final int ES = 2;
    private static final int GER = 3;
    private static final int MON = 4;
    private static final int NG = 5;                       // aninhado na geracao (corrigir): Error, nada publicado
    private static final int NE2 = 6;                      // aninhado na etapa 2 (corrigir): devolve o objeto em construcao
    private static final int CW = 7;
    private static final int PLAIN = 0;

    private static int oks;
    private static int falhas;
    /** Dose: alvo de pedidos por configuracao de carga e fator das demais baterias. */
    private static long alvo = 50_000;
    private static int fator = 3;
    private static String dose = "rapido";
    private static java.util.Set<String> so = new java.util.HashSet<>();

    private static boolean quer(String nome) {
        return so.isEmpty() || so.contains(nome);
    }

    private BateriaPorta() {
    }

    // ------------------------------------------------------------------------------------------------ relatorio

    /** Uma checagem com contagem de violacoes e o primeiro exemplo. */
    static final class Item {
        final String nome;
        final LongAdder n = new LongAdder();
        final AtomicReference2 primeiro = new AtomicReference2();

        Item(String nome) {
            this.nome = nome;
        }

        void viol(String detalhe) {
            n.increment();
            primeiro.por(detalhe);
        }
    }

    /** Guarda o primeiro texto. */
    static final class AtomicReference2 {
        private volatile String v;

        synchronized void por(String s) {
            if (v == null) {
                v = s;
            }
        }

        String ler() {
            return v;
        }
    }

    /** Conjunto de checagens de um cenario. */
    static final class Chk {
        final String cenario;
        final List<Item> itens = new CopyOnWriteArrayList<>();
        final long t0 = System.nanoTime();

        Chk(String cenario) {
            this.cenario = cenario;
        }

        Item item(String nome) {
            for (Item i : itens) {
                if (i.nome.equals(nome)) {
                    return i;
                }
            }
            Item i = new Item(nome);
            itens.add(i);
            return i;
        }

        void exigir(String nome, boolean ok, String detalhe) {
            Item i = item(nome);
            if (!ok) {
                i.viol(detalhe);
            }
        }

        void relatar() {
            System.out.println("[bateria]        [" + cenario + "] " + TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - t0) + " s");
            for (Item i : itens) {
                boolean ok = i.n.sum() == 0;
                if (ok) {
                    oks++;
                    System.out.println("[bateria] ok     [" + cenario + "] " + i.nome);
                } else {
                    falhas++;
                    System.out.println("[bateria] FALHOU [" + cenario + "] " + i.nome + " (" + i.n.sum() + " violacao(oes); primeira: "
                            + i.primeiro.ler() + ")");
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ montagem

    /** Guarda falsa do B que sabe quem esta carregando depois de passar: a fase so abre com 0 threads de fora carregando. */
    static final class GuardaBat extends JogoFalso.GuardaFalsa {
        static final ThreadLocal<Boolean> PASSOU = ThreadLocal.withInitial(() -> Boolean.FALSE);
        /** A thread anunciou (gancho VAI_VOLTAR) que vai voltar a carregar ela mesma: ai a guarda e obrigatoria. */
        static final ThreadLocal<Boolean> VOLTANDO = ThreadLocal.withInitial(() -> Boolean.FALSE);
        private final Object m = new Object();
        /** O jogo falso: a guarda e uma chamada ao jogo, entao quem passa por ela nao pode segurar trava nossa. */
        volatile JogoFalso jogo;
        /** Passagens que tiveram de esperar a fase (pedida ou aberta) fechar: prova que a checagem "fora da fase" nao e vazia. */
        final AtomicInteger esperaram = new AtomicInteger();
        private boolean pedida;
        private int emCarga;

        @Override
        public void passar() {
            passagens.incrementAndGet();
            JogoFalso j = jogo;
            if (j != null && j.conferirTravas) {
                j.conferirSemTravaNossa();
            }
            synchronized (m) {
                if (pedida || fase) {
                    esperaram.incrementAndGet();
                }
                while (pedida || fase) {
                    try {
                        m.wait();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                emCarga++;
            }
            PASSOU.set(Boolean.TRUE);
        }

        /** Chamado pelo teste quando o pedido da thread acabou: ela ja nao esta carregando "depois de passar". */
        void terminei() {
            VOLTANDO.set(Boolean.FALSE);
            if (PASSOU.get()) {
                PASSOU.set(Boolean.FALSE);
                synchronized (m) {
                    emCarga--;
                    m.notifyAll();
                }
            }
        }

        /** Abre a fase falsa do B: espera quem ja passou acabar; so entao a fase vale (ninguem de fora carrega nela). */
        void abrir() {
            synchronized (m) {
                pedida = true;
                while (emCarga > 0) {
                    try {
                        m.wait(20);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                fase = true;
            }
        }

        void fechar() {
            synchronized (m) {
                fase = false;
                pedida = false;
                m.notifyAll();
            }
        }
    }

    /** Diario que so conta e guarda as primeiras linhas. */
    static final class DiarioBat implements Diario {
        final LongAdder n = new LongAdder();
        final ConcurrentLinkedQueue<String> primeiras = new ConcurrentLinkedQueue<>();

        @Override
        public void aviso(String texto, Throwable erro) {
            n.increment();
            if (primeiras.size() < 20) {
                primeiras.add(texto);
            }
        }
    }

    static final class M {
        final QuemEPadrao quem = new QuemEPadrao();
        final TesteNucleoPorta.RelogioFalso relogio = new TesteNucleoPorta.RelogioFalso();
        final DiarioBat diario = new DiarioBat();
        final GuardaBat guarda = new GuardaBat();
        final JogoFalso jogo = new JogoFalso(guarda);
        final Portas portas;
        final PortaMundo porta;
        final LongAdder semGuarda = new LongAdder();
        final LongAdder naFase = new LongAdder();

        M(Modo modo, Parametros p) {
            portas = new Portas(quem, new TravaPorMX(quem), relogio, diario);
            porta = portas.novoMundo("bat", modo, p, guarda, (x, z) -> jogo.loadChunk(x, z, null));
            jogo.porta = porta;
            guarda.jogo = jogo;
            portas.definirGancho((ponto, mundo, x, z) -> {
                if (ponto == hoshiestar.j21.porta.GanchoTeste.Ponto.VAI_VOLTAR) {
                    GuardaBat.VOLTANDO.set(Boolean.TRUE);
                }
            });
        }

        long c(Contador k) {
            return porta.contadores().valor(k);
        }

        long e(Executa k) {
            return porta.contadores().executa(k);
        }

        /** O que toda thread de fora que carrega ela mesma tem de ter feito: passado pela guarda e fora da fase. */
        void conferirGuarda(Item semGuardaItem, Item naFaseItem, long k) {
            if (GuardaBat.VOLTANDO.get()) {
                String n = Thread.currentThread().getName();
                if (!GuardaBat.PASSOU.get()) {
                    semGuardaItem.viol("thread " + n + " voltou a carregar " + k + " sem passar pela guarda do B");
                } else if (guarda.fase) {
                    naFaseItem.viol("thread " + n + " voltou e carregou " + k + " com a fase aberta");
                }
            }
        }
    }

    /** A principal falsa: tarefas postadas, dreno, fase do B (opcional) e atrasos (opcionais). */
    static final class PrincipalBat extends Thread {
        final M m;
        final ConcurrentLinkedQueue<Runnable> tarefas = new ConcurrentLinkedQueue<>();
        volatile boolean parar;
        volatile boolean usarFase;
        volatile long pausaMaxNs;          // pausa aleatoria antes de cada dreno (tick longo)
        volatile int pausaUm;              // 1 em cada N ticks tem pausa (0 = todos)
        volatile BooleanSupplier semDreno; // true = a principal esta parando e nao drena mais (so o que a parada/rebaixamento acordar sai da fila)
        /** Maior numero de pedidos executados numa chamada de drenar() (so a principal escreve). */
        volatile int maiorDreno;

        PrincipalBat(M m) {
            super(PRINC);
            this.m = m;
            setDaemon(true);
        }

        void ligar() {
            m.quem.definirPrincipal(this);
            m.jogo.principal = this;
            start();
        }

        @Override
        public void run() {
            Random rnd = new Random(7);
            int it = 0;
            while (!parar) {
                boolean fez = false;
                Runnable r;
                while ((r = tarefas.poll()) != null) {
                    r.run();
                    fez = true;
                }
                it++;
                if (usarFase && (it & 31) == 0) {
                    m.guarda.abrir();
                    LockSupport.parkNanos(300_000);
                    m.guarda.fechar();
                }
                long pausa = pausaMaxNs;
                if (pausa > 0 && (pausaUm <= 1 || rnd.nextInt(pausaUm) == 0)) {
                    LockSupport.parkNanos(1 + rnd.nextLong(pausa));
                }
                BooleanSupplier sd = semDreno;
                int n = sd != null && sd.getAsBoolean() ? 0 : m.porta.drenar();
                if (n > maiorDreno) {
                    maiorDreno = n;
                }
                m.jogo.tickAssincrono();
                if (n == 0 && !fez) {
                    Thread.yield();
                    LockSupport.parkNanos(5_000);
                }
            }
        }

        void fim() throws InterruptedException {
            parar = true;
            join(10_000);
        }
    }

    /** Se um cenario passar do prazo, e travamento: imprime e derruba a JVM (saida 2). */
    static final class Vigia {
        private volatile long ate;
        private volatile String onde = "";

        Vigia() {
            Thread t = new Thread(() -> {
                for (;;) {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        return;
                    }
                    long a = ate;
                    if (a != 0 && System.nanoTime() - a > 0) {
                        System.out.println("[bateria] TRAVOU no cenario \"" + onde + "\" (o vigia derrubou a JVM)");
                        for (ThreadInfo ti : MX.dumpAllThreads(true, true)) {
                            if (!ti.getThreadName().startsWith("Reference") && !ti.getThreadName().startsWith("Signal")
                                    && !ti.getThreadName().startsWith("Finalizer") && !ti.getThreadName().startsWith("Common")) {
                                System.out.println(ti.getThreadName() + " " + ti.getThreadState());
                                StackTraceElement[] st = ti.getStackTrace();
                                for (int i = 0; i < Math.min(st.length, 8); i++) {
                                    System.out.println("    " + st[i]);
                                }
                            }
                        }
                        System.out.flush();
                        Runtime.getRuntime().halt(2);
                    }
                }
            }, "vigia-bateria");
            t.setDaemon(true);
            t.start();
        }

        void armar(String cenario, long segundos) {
            onde = cenario;
            ate = System.nanoTime() + TimeUnit.SECONDS.toNanos(segundos);
        }

        void desarmar() {
            ate = 0;
        }
    }

    private static final Vigia VIGIA = new Vigia();

    /** Amostrador de pilhas: principal nunca espera; ninguem BLOCKED em codigo nosso; espera so em Pedido.esperar. */
    static final class Amostrador {
        final Item principalEsperou;
        final Item bloqueadoNosso;
        final Item esperaIndevida;
        final AtomicBoolean parar = new AtomicBoolean();
        final Thread t;
        final AtomicLong amostras = new AtomicLong();

        Amostrador(Chk ck) {
            principalEsperou = ck.item("a principal nunca espera (pilhas amostradas: nada de Pedido.esperar na principal)");
            bloqueadoNosso = ck.item("nenhuma thread BLOCKED dentro do nosso codigo (nenhuma trava nossa)");
            esperaIndevida = ck.item("nenhuma thread espera a carga de outra (so Pedido.esperar, e so as de fora, pela principal)");
            t = new Thread(() -> {
                while (!parar.get()) {
                    try {
                        Thread.sleep(40);
                    } catch (InterruptedException e) {
                        return;
                    }
                    ThreadInfo[] tis = MX.dumpAllThreads(false, false);
                    amostras.incrementAndGet();
                    for (ThreadInfo ti : tis) {
                        analisar(ti);
                    }
                }
            }, "amostrador-bateria");
            t.setDaemon(true);
        }

        void iniciar() {
            t.start();
        }

        void fim() throws InterruptedException {
            parar.set(true);
            t.join(5000);
        }

        private void analisar(ThreadInfo ti) {
            String nome = ti.getThreadName();
            StackTraceElement[] st = ti.getStackTrace();
            boolean emEspera = false;
            for (StackTraceElement f : st) {
                if (f.getClassName().equals("hoshiestar.j21.porta.Pedido") && f.getMethodName().equals("esperar")) {
                    emEspera = true;
                }
            }
            if (nome.equals(PRINC) && emEspera) {
                principalEsperou.viol("a principal estava em Pedido.esperar: " + resumo(st));
            }
            StackTraceElement primeiro = null;
            for (StackTraceElement f : st) {
                String c = f.getClassName();
                if (!c.startsWith("java.") && !c.startsWith("jdk.") && !c.startsWith("sun.")) {
                    primeiro = f;
                    break;
                }
            }
            if (primeiro == null || !primeiro.getClassName().startsWith("hoshiestar.j21.porta.")) {
                return;
            }
            Thread.State s = ti.getThreadState();
            if (s == Thread.State.BLOCKED && ti.getLockInfo() != null && ti.getLockInfo().getClassName().startsWith("java.util.concurrent.ConcurrentHashMap")) {
                return;        // trava interna do ConcurrentHashMap (no da tabela): nao e nossa
            }
            if (s == Thread.State.BLOCKED) {
                bloqueadoNosso.viol(nome + " BLOCKED em " + primeiro);
            } else if ((s == Thread.State.WAITING || s == Thread.State.TIMED_WAITING) && !primeiro.getClassName().endsWith(".Pedido")) {
                esperaIndevida.viol(nome + " esperando em " + primeiro);
            }
        }

        private static String resumo(StackTraceElement[] st) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < Math.min(6, st.length); i++) {
                b.append(st[i]).append(" < ");
            }
            return b.toString();
        }
    }

    // ------------------------------------------------------------------------------------------------ utilidades

    static boolean esperarAte(BooleanSupplier cond, long ms) {
        return TesteNucleoPorta.esperarAte(cond, ms);
    }

    static Thread fora(String nome, Runnable r) {
        return TesteNucleoPorta.fora(nome, r);
    }

    /** Espera as threads; as que passam do prazo derrubam a JVM pelo vigia. */
    static void juntar(List<Thread> ts) throws InterruptedException {
        for (Thread t : ts) {
            t.join();
        }
    }

    /** Limite do vigia: o normal, ou 80 s na dose das mutacoes (para o defeito que trava custar pouco). */
    static long lim(long normal) {
        return dose.equals("mutacao") ? Math.min(normal, 80) : normal;
    }

    static int idDe(long k) {
        return ((int) (k >> 32) << 8) | ((int) k & 255);
    }

    // ------------------------------------------------------------------------------------------------ 1. carga grande

    /** Descreve a rodada da carga grande: o tipo de cada chunk e quem o pede. */
    static final class Plano {
        final int[] tipo = new int[R];
        final boolean[] orfa = new boolean[R];
        final Modo modo;
        final boolean a10;

        Plano(Modo modo, boolean a10) {
            this.modo = modo;
            this.a10 = a10;
            for (int id = 0; id < R; id++) {
                boolean par = (id & 1) == 0;
                int t;
                if (id % 13 == 5) {
                    t = PRIN;
                } else if (id % 5 == 2) {
                    t = ES;
                } else if (id % 11 == 4) {
                    t = GER;
                } else if (a10 && id % 7 == 3) {
                    t = MON;
                } else if (modo == Modo.CORRIGIR && par && id % 67 == 13) {
                    t = NG;
                } else if (modo == Modo.CORRIGIR && !par && id % 61 == 11) {
                    t = NE2;
                } else if (id % 9 == 1) {
                    t = CW;
                } else {
                    t = PLAIN;
                }
                tipo[id] = t;
                orfa[id] = id % 53 == 7 && (t == PLAIN || t == ES);
            }
        }
    }

    /** Estado da carga grande de uma configuracao. */
    static final class Carga {
        final M m;
        final Plano plano;
        final int nT;
        final Chk ck;
        volatile AtomicIntegerArray tent = new AtomicIntegerArray(R);
        volatile AtomicIntegerArray tentN = new AtomicIntegerArray(R);
        final Object gerente = new Object();
        final Object[] monitores = {new Object(), new Object()};
        final LongAdder ngLancou = new LongAdder();
        final ConcurrentLinkedQueue<Integer> prinFila = new ConcurrentLinkedQueue<>();
        final LongAdder prinFeitos = new LongAdder();
        /** Pedidos feitos pela bateria (cada chamada a loadChunk/cwLoadChunk de pedir()): a dose. O PEDIDOS do nucleo conta
         * tambem a reentrada da principal no dreno (cada pedido entregue conta 2), entao nao serve de dose. */
        final LongAdder pedidosFeitos = new LongAdder();
        long nNG;
        long nNE2;
        long nOrfaPlain;
        long nOrfaEs;
        long nES;
        long nGER;
        long nPRIN;
        long nMON;
        final Item umaVez;
        final Item threadCerta;
        final Item retornoCerto;
        final Item orfaSome;
        final Item ngErro;
        final Item inesperada;
        final Item semGuarda;
        final Item naFase;

        Carga(Modo modo, int nT, boolean a10) {
            this.plano = new Plano(modo, a10);
            this.nT = nT;
            this.m = new M(modo, new Parametros(1000, 600_000, 60_000, a10, true, true));
            this.ck = new Chk("carga " + modo + " T=" + nT + (a10 ? " A10" : ""));
            umaVez = ck.item("cada carga executada uma vez so (nenhuma publicacao dupla; aninhado de geracao: nenhuma)");
            threadCerta = ck.item("cada carga na thread certa (principal; excecoes (a) E/S, (b) gerenciador; A10; contar: a propria)");
            retornoCerto = ck.item("quem pediu recebe o objeto que esta no mapa");
            orfaSome = ck.item("orfa de excecao apanhada some no finally antes do proximo pedido");
            ngErro = ck.item("aninhado verdadeiro na geracao: Error, nada publicado, registro limpo");
            inesperada = ck.item("nenhuma excecao inesperada");
            semGuarda = ck.item("carga na propria thread de fora so depois de passar pela guarda do B");
            naFase = ck.item("carga de fora nunca com a fase (falsa) do B aberta");
        }

        void ligarGanchos() {
            JogoFalso j = m.jogo;
            java.util.function.LongConsumer dentro = k -> {
                int id = idDe(k);
                int x = (int) (k >> 32);
                int z = (int) k;
                int tp = plano.tipo[id];
                if (plano.orfa[id] && tent.getAndIncrement(id) == 0) {
                    throw new RuntimeException("gerador/ouvinte falhou (orfa) " + id);
                }
                if ((tp == NG || tp == NE2) && tentN.getAndIncrement(id) == 0) {
                    j.loadChunk(x, z, null);          // o mesmo chunk pedido de dentro da propria carga: aninhado verdadeiro
                }
            };
            j.dentroDaEtapa2 = dentro;
            j.dentroDaGeracao = dentro;
            j.ouvinte = k -> {
                m.conferirGuarda(semGuarda, naFase, k);
                if (plano.tipo[idDe(k)] == MON) {
                    // a principal (se a thread entregasse) precisaria do monitor que a dona segura: com A10 ninguem entrega
                    synchronized (monitores[idDe(k) % monitores.length]) {
                        monitores[0].hashCode();
                    }
                }
            };
            for (Object o : monitores) {
                j.permitir(o);
            }
            j.permitir(gerente);
            m.quem.definirGerenciador(gerente);
        }

        /** Um pedido de uma thread (ou da principal). */
        void pedir(int id) {
            int x = id >>> 8;
            int z = id & 255;
            long k = JogoFalso.k(x, z);
            int tp = plano.tipo[id];
            for (int tentativa = 0; tentativa < 2; tentativa++) {
                try {
                    pedidosFeitos.increment();
                    JogoFalso.Chunk ch = tp == CW ? m.jogo.cwLoadChunk(x, z) : m.jogo.loadChunk(x, z, null);
                    if (tp == NG) {
                        ngErro.viol("o aninhado de geracao " + id + " nao lancou Error (devolveu " + ch + ")");
                    } else if (ch == null || ch != m.jogo.mapa.get(k)) {
                        retornoCerto.viol("chunk " + id + " devolveu " + ch + " e o mapa tem " + m.jogo.mapa.get(k));
                    }
                    return;
                } catch (ErroAninhado e) {
                    if (tp != NG) {
                        inesperada.viol("ErroAninhado em chunk " + id + " de tipo " + tp);
                    } else {
                        ngLancou.increment();
                        if (m.porta.entradaDe(x, z) != null || m.porta.pilhaDaThreadAtual() != 0) {
                            ngErro.viol("depois do Error de " + id + " ficou entrada ou pilha");
                        }
                    }
                    return;
                } catch (RuntimeException e) {
                    if (!plano.orfa[id]) {
                        inesperada.viol("chunk " + id + ": " + e);
                        return;
                    }
                    if (m.porta.entradaDe(x, z) != null || m.porta.pilhaDaThreadAtual() != 0) {
                        orfaSome.viol("depois da excecao engolida de " + id + " a entrada ainda existe: " + m.porta.entradaDe(x, z));
                    }
                } finally {
                    m.guarda.terminei();
                }
            }
        }

        void rodada(int rodada) throws InterruptedException {
            m.jogo.mapa.clear();
            m.jogo.disco.clear();
            m.jogo.publicacoes.clear();
            m.jogo.quemPublicou.clear();
            tent = new AtomicIntegerArray(R);
            tentN = new AtomicIntegerArray(R);
            Modo modo = plano.modo;
            int nES2 = 2;
            List<List<Integer>> fora = new ArrayList<>();
            for (int i = 0; i < nT; i++) {
                fora.add(new ArrayList<>());
            }
            List<List<Integer>> es = new ArrayList<>();
            List<List<Integer>> mon = new ArrayList<>();
            for (int i = 0; i < nES2; i++) {
                es.add(new ArrayList<>());
                mon.add(new ArrayList<>());
            }
            List<Integer> ger = new ArrayList<>();
            int prin = 0;
            for (int id = 0; id < R; id++) {
                if ((id & 1) == 1) {
                    m.jogo.disco.add(JogoFalso.k(id >>> 8, id & 255));
                }
                int tp = plano.tipo[id];
                boolean exclusivo = plano.orfa[id] || tp == NG || tp == NE2;
                switch (tp) {
                    case PRIN:
                        prinFila.add(id);
                        prin++;
                        nPRIN++;
                        break;
                    case ES:
                        es.get(id % nES2).add(id);
                        nES++;
                        if (plano.orfa[id]) {
                            nOrfaEs++;
                        }
                        break;
                    case GER:
                        ger.add(id);
                        nGER++;
                        break;
                    case MON:
                        mon.get(id % nES2).add(id);
                        nMON++;
                        break;
                    default:
                        fora.get(id % nT).add(id);
                        if (tp == NG) {
                            nNG++;
                        } else if (tp == NE2) {
                            nNE2++;
                        } else if (plano.orfa[id]) {
                            nOrfaPlain++;
                        }
                        if (!exclusivo && nT > 1 && modo != Modo.CONTAR) {
                            int outro = (id / 7 + id + 1) % nT;
                            if (outro != id % nT) {
                                fora.get(outro).add(id);          // duplicado de proposito: dois pedidos do mesmo chunk
                            }
                        }
                        break;
                }
            }
            Random rnd = new Random(1234L + rodada);
            List<Thread> ts = new ArrayList<>();
            for (int i = 0; i < nT; i++) {
                List<Integer> l = fora.get(i);
                Collections.shuffle(l, rnd);
                ts.add(new Thread(() -> {
                    for (int id : l) {
                        pedir(id);
                    }
                }, "fora-" + i));
            }
            for (int i = 0; i < nES2; i++) {
                List<Integer> l = es.get(i);
                ts.add(new Thread(() -> {
                    for (int id : l) {
                        pedir(id);
                    }
                }, QuemEPadrao.PREFIXO_ES + "-" + i));
                List<Integer> lm = mon.get(i);
                int qual = i;
                ts.add(new Thread(() -> {
                    for (int id : lm) {
                        synchronized (monitores[qual]) {
                            pedir(id);
                        }
                    }
                }, "mon-" + i));
            }
            ts.add(new Thread(() -> {
                for (int id : ger) {
                    synchronized (gerente) {
                        pedir(id);
                    }
                }
            }, "ger-0"));
            for (Thread t : ts) {
                t.setDaemon(true);
            }
            long feitosAntes = prinFeitos.sum();
            PrincipalBat p = principal;
            final int nPrinRodada = prin;
            p.tarefas.add(() -> {
                Integer id;
                while ((id = prinFila.poll()) != null) {
                    pedir(id);
                    prinFeitos.increment();
                }
            });
            for (Thread t : ts) {
                t.start();
            }
            juntar(ts);
            boolean ok = esperarAte(() -> prinFeitos.sum() - feitosAntes >= nPrinRodada, 60_000);
            ck.exigir("a principal terminou os proprios pedidos da rodada", ok, "feitos=" + (prinFeitos.sum() - feitosAntes) + " de " + nPrinRodada);
            conferirRodada();
        }

        PrincipalBat principal;

        void conferirRodada() {
            JogoFalso j = m.jogo;
            for (int id = 0; id < R; id++) {
                int x = id >>> 8;
                int z = id & 255;
                long k = JogoFalso.k(x, z);
                int tp = plano.tipo[id];
                int esperadas = tp == NG ? 0 : 1;
                int pubs = j.publicacoes(x, z);
                if (pubs != esperadas) {
                    umaVez.viol("chunk " + id + " (tipo " + tp + ") publicado " + pubs + " vez(es), esperado " + esperadas);
                }
                if (pubs == 1) {
                    String q = j.quemPublicou.get(k);
                    boolean certa;
                    switch (tp) {
                        case ES:
                            certa = q.startsWith(QuemEPadrao.PREFIXO_ES);
                            break;
                        case GER:
                            certa = q.startsWith("ger-");
                            break;
                        case MON:
                            certa = q.startsWith("mon-");
                            break;
                        case PRIN:
                            certa = q.equals(PRINC);
                            break;
                        default:
                            certa = plano.modo == Modo.CONTAR ? q.startsWith("fora-") : q.equals(PRINC);
                            break;
                    }
                    if (!certa) {
                        threadCerta.viol("chunk " + id + " (tipo " + tp + ") foi carregado por " + q);
                    }
                }
            }
            ck.exigir("registro e fila vazios no fim da rodada", m.porta.tamanhoRegistro() == 0 && m.porta.tamanhoFila() == 0,
                    "registro=" + m.porta.tamanhoRegistro() + " fila=" + m.porta.tamanhoFila());
        }
    }

    static void carga(Modo modo, int nT, boolean a10, long pedidos) throws Exception {
        long t0 = System.nanoTime();
        Carga c = new Carga(modo, nT, a10);
        VIGIA.armar(c.ck.cenario, lim(120));
        c.m.portas.fimDoPrimeiroTick();
        c.ligarGanchos();
        c.m.jogo.conferirACada = a10 ? 8 : (dose.equals("completo") ? 32 : 64);
        c.m.jogo.sincronizadoresACada = 16;
        PrincipalBat p = new PrincipalBat(c.m);
        p.usarFase = true;
        c.principal = p;
        p.ligar();
        Amostrador am = new Amostrador(c.ck);
        am.iniciar();
        int rodada = 0;
        while (c.pedidosFeitos.sum() < pedidos) {
            VIGIA.armar(c.ck.cenario + " (rodada " + rodada + ")", lim(120));   // por rodada: a dose cheia so tem mais rodadas
            c.rodada(rodada++);
        }
        am.fim();
        p.fim();
        VIGIA.desarmar();
        Modo modo2 = c.plano.modo;
        PortaMundo pm = c.m.porta;
        Chk ck = c.ck;
        boolean contar = modo2 == Modo.CONTAR;
        ck.exigir("os pedidos da bateria passaram do alvo (e o PEDIDOS do nucleo conta pelo menos esses)",
                c.pedidosFeitos.sum() >= pedidos && c.m.c(Contador.PEDIDOS) >= c.pedidosFeitos.sum(),
                "pedidos da bateria=" + c.pedidosFeitos.sum() + " PEDIDOS=" + c.m.c(Contador.PEDIDOS));
        ck.exigir("caminhos normais nunca vistos como aninhados (nenhum aninhado fora dos injetados)",
                c.m.c(Contador.ANINHADO) == c.nNG + c.nNE2 && c.m.c(Contador.ANINHADO_SEM_FINALLY) == 0 && c.m.c(Contador.ORFA_PROVAVEL) == 0
                        && c.m.c(Contador.CRUZADO) == 0 && c.m.c(Contador.SEM_ENTRADA) == 0 && c.m.c(Contador.ANOMALIA_PILHA) == 0
                        && c.m.c(Contador.ANOMALIA_ORDEM) == 0,
                pm.contadores().foto().toString() + " esperado aninhado=" + (c.nNG + c.nNE2));
        ck.exigir("aninhado verdadeiro detectado: geracao = Error (so corrigir), etapa 2 = devolve o objeto (so corrigir)",
                c.m.c(Contador.ERRO_ANINHADO_LANCADO) == c.nNG && c.ngLancou.sum() == c.nNG && c.m.c(Contador.DEVOLVIDO_EM_CONSTRUCAO) == c.nNE2,
                "nNG=" + c.nNG + " lancados=" + c.m.c(Contador.ERRO_ANINHADO_LANCADO) + "/" + c.ngLancou.sum() + " nNE2=" + c.nNE2
                        + " devolvidos=" + c.m.c(Contador.DEVOLVIDO_EM_CONSTRUCAO));
        ck.exigir("excecoes (a) E/S e (b) gerenciador contadas uma por pedido",
                c.m.e(Executa.ES) == c.nES + c.nOrfaEs && c.m.e(Executa.GERENCIADOR) == c.nGER,
                "ES=" + c.m.e(Executa.ES) + " esperado " + (c.nES + c.nOrfaEs) + " GER=" + c.m.e(Executa.GERENCIADOR) + " esperado " + c.nGER);
        ck.exigir("A10: thread com monitor nao entrega (TRAVA por pedido) e as outras entregam",
                a10 ? c.m.e(Executa.TRAVA) == c.nMON && c.m.c(Contador.TRAVA_PROVAVEL) == 0 : c.m.e(Executa.TRAVA) == 0,
                "TRAVA=" + c.m.e(Executa.TRAVA) + " esperado " + (a10 ? c.nMON : 0));
        ck.exigir(contar ? "contar: ninguem entrega, cada thread carrega a propria" : "entregas = dreno (cada pedido entregue foi carregado na principal)",
                contar ? c.m.c(Contador.ENTREGUES) == 0 && c.m.e(Executa.CONTAR) > 0
                        : c.m.c(Contador.ENTREGUES) == c.m.c(Contador.DRENADOS) && c.m.e(Executa.ENTREGUE) == c.m.c(Contador.ENTREGUES),
                pm.contadores().foto().toString());
        ck.exigir("erro na carga drenada = orfas de excecao + aninhado de geracao (relancado em quem pediu)",
                contar || c.m.c(Contador.ERRO_NA_CARGA_DRENADA) == c.nOrfaPlain + c.nNG,
                "erro drenado=" + c.m.c(Contador.ERRO_NA_CARGA_DRENADA) + " esperado " + (c.nOrfaPlain + c.nNG));
        ck.exigir("sem prazo, sem volta, sem recuo e sem parada nesta carga", c.m.c(Contador.PRAZO_VENCIDO) == 0
                && c.m.c(Contador.VOLTAS_PELA_GUARDA) == (a10 ? c.nMON : 0) && c.m.e(Executa.RECUO) == 0 && c.m.e(Executa.PARADA) == 0,
                pm.contadores().foto().toString());
        ck.exigir("nenhum erro nosso, nenhum rebaixamento", c.m.c(Contador.ERRO_NOSSO) == 0 && c.m.c(Contador.REBAIXAMENTOS) == 0 && pm.modo() == modo2,
                pm.contadores().foto().toString());
        ck.exigir("nenhuma trava nossa segurada ao chamar o jogo (ThreadMXBean: monitores em 1 de " + c.m.jogo.conferirACada
                + " publicacoes, sincronizadores em 1 de " + (c.m.jogo.conferirACada * c.m.jogo.sincronizadoresACada) + ")",
                c.m.jogo.travasNossasVistas.get() == 0, "vistas=" + c.m.jogo.travasNossasVistas.get());
        ck.exigir("o amostrador rodou", am.amostras.get() >= 1, "amostras=" + am.amostras.get());
        // so as threads de fora comuns (nT) e as com monitor (2) entregam, e cada uma tem no maximo um pedido na fila
        ck.exigir("o dreno tem fim: uma chamada de drenar() nunca executa mais pedidos do que threads que podem entregar",
                p.maiorDreno <= nT + 2, "maior dreno=" + p.maiorDreno + " threads que entregam=" + (nT + 2));
        c.ck.relatar();
        System.out.println("[bateria]        carga " + modo + " T=" + nT + (a10 ? " A10" : "") + ": " + c.pedidosFeitos.sum() + " pedidos da bateria ("
                + c.m.c(Contador.PEDIDOS) + " chamadas a entrada, com a reentrada do dreno), " + c.m.c(Contador.ENTREGUES) + " entregues, " + (c.m.jogo.publicacoes.size()) + " chunks na ultima rodada, "
                + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) + " ms, " + am.amostras.get() + " amostras de pilha");
    }

    // ------------------------------------------------------------------------------------------------ 2. cruzado em massa

    /** A thread de E/S carrega o chunk; a principal pede o mesmo: nenhuma espera a outra (a E/S so solta depois de a principal voltar). */
    static void cruzadoEmMassa(int porThread) throws Exception {
        Chk ck = new Chk("cruzado em massa");
        VIGIA.armar(ck.cenario, lim(180));
        M m = new M(Modo.PRINCIPAL, new Parametros(5000, 600_000, 60_000, false, true, true));
        m.portas.fimDoPrimeiroTick();
        m.quem.definirPrincipal(Thread.currentThread());
        m.jogo.principal = Thread.currentThread();
        int nES = 4;
        LinkedBlockingQueue<Long> andamento = new LinkedBlockingQueue<>();
        ConcurrentHashMap<Long, CountDownLatch> solta = new ConcurrentHashMap<>();
        AtomicBoolean abortar = new AtomicBoolean();
        Item esEsperou = ck.item("a thread de E/S nao fica esperando a principal (nem a principal a E/S)");
        m.jogo.dentroDaGeracao = k -> {
            if (Thread.currentThread().getName().startsWith(QuemEPadrao.PREFIXO_ES)) {
                CountDownLatch l = new CountDownLatch(1);
                solta.put(k, l);
                andamento.add(k);
                try {
                    if (!l.await(3, TimeUnit.SECONDS)) {
                        esEsperou.viol("a principal nao voltou de loadChunk em 3 s para " + k + " (esperou a E/S)");
                        abortar.set(true);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < nES; i++) {
            int q = i;
            ts.add(fora(QuemEPadrao.PREFIXO_ES + "-" + i, () -> {
                for (int z = 0; z < porThread && !abortar.get(); z++) {
                    m.jogo.loadChunk(100 + q, z, null);
                }
            }));
        }
        long maiorMs = 0;
        int feitos = 0;
        while (feitos < nES * porThread && !abortar.get()) {
            Long k = andamento.poll(5, TimeUnit.SECONDS);
            if (k == null) {
                esEsperou.viol("nenhuma E/S chegou a carregar (esperado mais " + (nES * porThread - feitos) + ")");
                break;
            }
            long t0 = System.nanoTime();
            m.jogo.loadChunk((int) (k >> 32), (int) (long) k, null);
            maiorMs = Math.max(maiorMs, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
            solta.get(k).countDown();
            feitos++;
        }
        for (Thread t : ts) {
            t.join(10_000);
        }
        VIGIA.desarmar();
        ck.exigir("cruzado conta e publicacao por cima conta, uma por par", m.c(Contador.CRUZADO) == feitos
                && m.c(Contador.PUBLICACAO_POR_CIMA) == feitos, "cruzados=" + m.c(Contador.CRUZADO) + " por cima=" + m.c(Contador.PUBLICACAO_POR_CIMA)
                + " pares=" + feitos);
        ck.exigir("a principal voltou depressa de cada loadChunk cruzado", maiorMs < 1000, "maior=" + maiorMs + " ms");
        ck.exigir("carga de outra thread em transito nunca vista como aninhado (so como cruzado)",
                m.c(Contador.ANINHADO) == 0 && m.c(Contador.ANINHADO_SEM_FINALLY) == 0 && m.e(Executa.ANINHADO) == 0
                        && m.c(Contador.ERRO_ANINHADO_LANCADO) == 0 && m.c(Contador.ANOMALIA_PILHA) == 0 && m.c(Contador.ANOMALIA_ORDEM) == 0, m.porta.contadores().foto().toString());
        ck.exigir("registro limpo no fim", m.porta.tamanhoRegistro() == 0 && m.porta.pilhaDaThreadAtual() == 0, "registro=" + m.porta.tamanhoRegistro());
        ck.exigir("nenhuma trava nossa segurada ao chamar o jogo (ThreadMXBean, todas as publicacoes)", m.jogo.travasNossasVistas.get() == 0,
                "vistas=" + m.jogo.travasNossasVistas.get());
        ck.relatar();
    }

    // ------------------------------------------------------------------------------------------------ 3. prazo, tick longo, guarda

    /** Principal com ticks longos e cargas lentas; prazo curto: prazo so antes do comeco, nunca carga dupla, volta pela guarda. */
    static void prazoTickLongo(int nT, int porThread) throws Exception {
        Chk ck = new Chk("prazo e tick longo T=" + nT);
        long prazoMs = 15;
        VIGIA.armar(ck.cenario, lim(300));
        M m = new M(Modo.PRINCIPAL, new Parametros(5000, prazoMs, 0, false, true, true));
        m.portas.fimDoPrimeiroTick();
        Item semGuarda = ck.item("volta do prazo sempre pela guarda do B (a thread passou antes de carregar)");
        Item naFase = ck.item("carga de fora nunca com a fase (falsa) do B aberta");
        LongAdder longas = new LongAdder();
        Random rl = new Random(99);
        m.jogo.ouvinte = k -> {
            m.conferirGuarda(semGuarda, naFase, k);
            if (Thread.currentThread().getName().equals(PRINC)) {
                long ms;
                synchronized (rl) {
                    ms = rl.nextInt(8) == 0 ? 20 + rl.nextInt(40) : 0;
                }
                if (ms > 0) {
                    if (ms > prazoMs) {
                        longas.increment();
                    }
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(ms));
                }
            }
        };
        PrincipalBat p = new PrincipalBat(m);
        p.usarFase = true;
        p.pausaMaxNs = TimeUnit.MILLISECONDS.toNanos(40);
        p.pausaUm = 4;
        p.ligar();
        Amostrador am = new Amostrador(ck);
        am.iniciar();
        m.jogo.conferirACada = 1;
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < nT; i++) {
            int q = i;
            ts.add(new Thread(() -> {
                for (int z = 0; z < porThread; z++) {
                    try {
                        m.jogo.loadChunk(q, z, null);
                    } finally {
                        m.guarda.terminei();
                    }
                }
            }, "fora-" + i));
        }
        for (Thread t : ts) {
            t.setDaemon(true);
            t.start();
        }
        juntar(ts);
        am.fim();
        p.fim();
        VIGIA.desarmar();
        Item dupla = ck.item("prazo so antes do comeco: nunca carga dupla (cada chunk publicado 1 vez, por quem tinha de publicar)");
        for (int i = 0; i < nT; i++) {
            for (int z = 0; z < porThread; z++) {
                int pubs = m.jogo.publicacoes(i, z);
                String q = m.jogo.quemPublicou.get(JogoFalso.k(i, z));
                if (pubs != 1 || !(PRINC.equals(q) || ("fora-" + i).equals(q))) {
                    dupla.viol("chunk (" + i + "," + z + ") publicacoes=" + pubs + " por " + q);
                }
            }
        }
        long venc = m.c(Contador.PRAZO_VENCIDO);
        ck.exigir("o prazo venceu e a principal entregou (os dois caminhos foram exercitados)", venc > 0 && m.e(Executa.ENTREGUE) > 0,
                m.porta.contadores().foto().toString());
        ck.exigir("houve carga da principal mais longa que o prazo (tick longo) sem ninguem desistir dela", longas.sum() > 0, "longas=" + longas.sum());
        ck.exigir("toda entrega foi drenada ou desistiu uma vez (entregues = drenados + prazo vencido)",
                m.c(Contador.ENTREGUES) == m.c(Contador.DRENADOS) + venc, m.porta.contadores().foto().toString());
        ck.exigir("volta pela guarda: voltas = prazo vencido = passagens pela guarda (nada de volta sem guarda)",
                m.c(Contador.VOLTAS_PELA_GUARDA) == venc && m.e(Executa.VOLTA_PRAZO) == venc && m.guarda.passagens.get() == venc,
                "voltas=" + m.c(Contador.VOLTAS_PELA_GUARDA) + " prazo=" + venc + " passagens=" + m.guarda.passagens.get());
        ck.exigir("nenhuma trava nossa segurada ao chamar o jogo (ThreadMXBean, todas as publicacoes)", m.jogo.travasNossasVistas.get() == 0,
                "vistas=" + m.jogo.travasNossasVistas.get());
        ck.relatar();
        System.out.println("[bateria]        prazo T=" + nT + ": " + m.c(Contador.PEDIDOS) + " pedidos, prazo vencido " + venc + ", tick longo " + longas.sum());
    }

    // ------------------------------------------------------------------------------------------------ 4. recuo

    static void recuo(int nT, int k) throws Exception {
        Chk ck = new Chk("recuo T=" + nT);
        VIGIA.armar(ck.cenario, lim(120));
        M m = new M(Modo.PRINCIPAL, new Parametros(5000, 150, 60_000, false, true, true));
        m.jogo.conferirACada = 1000;
        m.portas.fimDoPrimeiroTick();
        Thread parada = new Thread(() -> { });
        m.quem.definirPrincipal(parada);                   // principal que nunca drena
        m.jogo.principal = parada;
        List<Thread> ts = new ArrayList<>();
        long[] ms = new long[nT];
        // as MESMAS threads fazem as duas partes: so assim "recuo vencido" prova que o recuo de quem pagou o prazo acaba
        CountDownLatch parte1 = new CountDownLatch(nT);
        CountDownLatch seguir = new CountDownLatch(1);
        for (int i = 0; i < nT; i++) {
            int q = i;
            ts.add(new Thread(() -> {
                try {
                    m.jogo.loadChunk(q, 0, null);                         // paga o prazo
                    m.guarda.terminei();
                    long t0 = System.nanoTime();
                    for (int z = 1; z < k; z++) {
                        m.jogo.loadChunk(q, z, null);                     // em recuo: carrega na hora
                        m.guarda.terminei();
                    }
                    ms[q] = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
                    parte1.countDown();
                    seguir.await();
                    for (int z = 0; z < 5; z++) {
                        m.jogo.loadChunk(q, 100 + z, null);               // recuo vencido: volta a entregar
                        m.guarda.terminei();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    m.guarda.terminei();
                }
            }, "fora-" + i));
        }
        for (Thread t : ts) {
            t.setDaemon(true);
            t.start();
        }
        parte1.await();
        long maior = 0;
        for (long v : ms) {
            maior = Math.max(maior, v);
        }
        ck.exigir("so o 1o pedido de cada thread paga o prazo; os outros carregam na hora (recuo)",
                m.c(Contador.PRAZO_VENCIDO) == nT && m.e(Executa.VOLTA_PRAZO) == nT && m.e(Executa.RECUO) == (long) nT * (k - 1) && m.c(Contador.ENTREGUES) == nT,
                m.porta.contadores().foto().toString());
        ck.exigir("em recuo nao espera (os " + (k - 1) + " pedidos de cada thread juntos levam menos que 1 prazo de 150 ms)", maior < 150, "maior=" + maior + " ms");
        // depois do recuo (relogio adiantado) as mesmas threads voltam a entregar e a principal carrega
        m.relogio.deslocamento.addAndGet(TimeUnit.SECONDS.toNanos(61));
        PrincipalBat p = new PrincipalBat(m);
        p.ligar();
        seguir.countDown();
        juntar(ts);
        p.fim();
        VIGIA.desarmar();
        Item umaVez = ck.item("cada carga uma vez so, na thread certa (propria durante o prazo e o recuo, principal depois)");
        for (int i = 0; i < nT; i++) {
            for (int z = 0; z < k; z++) {
                if (m.jogo.publicacoes(i, z) != 1 || !("fora-" + i).equals(m.jogo.quemPublicou.get(JogoFalso.k(i, z)))) {
                    umaVez.viol("chunk (" + i + "," + z + ") " + m.jogo.publicacoes(i, z) + " por " + m.jogo.quemPublicou.get(JogoFalso.k(i, z)));
                }
            }
            for (int z = 0; z < 5; z++) {
                if (m.jogo.publicacoes(i, 100 + z) != 1 || !PRINC.equals(m.jogo.quemPublicou.get(JogoFalso.k(i, 100 + z)))) {
                    umaVez.viol("chunk (" + i + "," + (100 + z) + ") " + m.jogo.publicacoes(i, 100 + z) + " por "
                            + m.jogo.quemPublicou.get(JogoFalso.k(i, 100 + z)));
                }
            }
        }
        ck.exigir("recuo vencido: a thread volta a entregar (uma entrega por pedido)", m.e(Executa.ENTREGUE) == (long) nT * 5,
                m.porta.contadores().foto().toString());
        ck.exigir("toda volta pela guarda (passagens = voltas)", m.guarda.passagens.get() == m.c(Contador.VOLTAS_PELA_GUARDA)
                && m.c(Contador.VOLTAS_PELA_GUARDA) == (long) nT, "passagens=" + m.guarda.passagens.get() + " voltas=" + m.c(Contador.VOLTAS_PELA_GUARDA));
        ck.relatar();
    }

    // ------------------------------------------------------------------------------------------------ 5. parada e rebaixamento

    /** Principal presa na carga de E; M threads na fila; a parada (ou o rebaixamento) acorda so as M; E segue. */
    static void filaParadaRebaixa(boolean rebaixar, int rodadas, int nM) throws Exception {
        Chk ck = new Chk(rebaixar ? "rebaixamento acorda so a fila" : "parada acorda so a fila");
        VIGIA.armar(ck.cenario, lim(300));
        Item soAFila = ck.item("acorda exatamente os " + nM + " da fila (nem o em execucao, nem a menos)");
        Item voltaGuarda = ck.item("os acordados voltam pela guarda do B e carregam na propria thread, 1 vez");
        Item eSegue = ck.item("o pedido em execucao nao e acordado: termina na principal, 1 vez");
        Item semDesperdicio = ck.item("rebaixar para principal (corrigir->principal) nao acorda ninguem; subir e recusado");
        Item novoNaoEspera = ck.item("pedido novo depois da parada executa na hora (Executa.PARADA); depois de contar, na propria thread");
        Item releMapa = ck.item("quem volta rele o mapa: o chunk que outra thread carregou durante a espera nao e carregado de novo"
                + " (1 publicacao; quem voltou recebe o objeto do mapa)");
        for (int r = 0; r < rodadas; r++) {
            VIGIA.armar(ck.cenario + " (rodada " + r + ")", lim(120));
            M m = new M(rebaixar ? Modo.CORRIGIR : Modo.PRINCIPAL, new Parametros(5000, 600_000, 60_000, false, true, true));
            m.portas.fimDoPrimeiroTick();
            m.jogo.conferirACada = 1;
            CountDownLatch emE = new CountDownLatch(1);
            CountDownLatch solta = new CountDownLatch(1);
            long ke = JogoFalso.k(0, 0);
            m.jogo.ouvinte = k -> {
                if (k == ke) {
                    emE.countDown();
                    try {
                        solta.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            PrincipalBat p = new PrincipalBat(m);
            p.ligar();
            AtomicBoolean eVoltou = new AtomicBoolean();
            Thread e = fora("fora-E", () -> {
                m.jogo.loadChunk(0, 0, null);
                eVoltou.set(true);
            });
            emE.await();
            List<Thread> ts = new ArrayList<>();
            AtomicReferenceArray<JogoFalso.Chunk> recebeu = new AtomicReferenceArray<>(nM + 1);
            for (int i = 1; i <= nM; i++) {
                int q = i;
                if ((q & 1) == 0) {
                    m.jogo.disco.add(JogoFalso.k(1, q));              // metade no disco (syncChunkLoad), metade na geracao
                }
                ts.add(fora("fora-" + i, () -> {
                    try {
                        recebeu.set(q, m.jogo.loadChunk(1, q, null));
                    } finally {
                        m.guarda.terminei();
                    }
                }));
            }
            if (!esperarAte(() -> m.porta.tamanhoFila() == nM, 10_000)) {
                soAFila.viol("a fila nao chegou a " + nM + ": " + m.porta.tamanhoFila());
            }
            // durante a espera, uma excecao (a) carrega por inteiro 1 de cada 3 desses chunks (jogador chegando): quem voltar
            // depois tem de achar o chunk no mapa (o bilhete da volta manda reler). A carga acaba ANTES do acordar: sem
            // corrida livre (o cruzado em transito publica duas vezes por desenho, §3.5).
            String nomeEs = QuemEPadrao.PREFIXO_ES + "-pre";
            Thread pre = fora(nomeEs, () -> {
                for (int q = 3; q <= nM; q += 3) {
                    m.jogo.loadChunk(1, q, null);
                }
            });
            pre.join(10_000);
            if (rebaixar) {
                boolean r1 = m.porta.rebaixar(Modo.PRINCIPAL, "bateria");
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                if (!r1 || m.c(Contador.ACORDADOS_REBAIXAMENTO) != 0 || m.porta.tamanhoFila() != nM) {
                    semDesperdicio.viol("corrigir->principal: r1=" + r1 + " acordados=" + m.c(Contador.ACORDADOS_REBAIXAMENTO));
                }
                m.porta.rebaixar(Modo.CONTAR, "bateria");
                if (m.porta.rebaixar(Modo.PRINCIPAL, "subir")) {
                    semDesperdicio.viol("subir de contar para principal foi aceito");
                }
            } else {
                m.portas.levantarParada();
            }
            for (Thread t : ts) {
                t.join(15_000);
                if (t.isAlive()) {
                    soAFila.viol("a thread " + t.getName() + " nao foi acordada em 15 s");
                }
            }
            long acordados = rebaixar ? m.c(Contador.ACORDADOS_REBAIXAMENTO) : m.c(Contador.ACORDADOS_PARADA);
            long voltas = rebaixar ? m.e(Executa.VOLTA_REBAIXOU) : m.e(Executa.VOLTA_PARADA);
            if (acordados != nM || voltas != nM || m.c(Contador.DRENADOS) != 0) {
                soAFila.viol("acordados=" + acordados + " voltas=" + voltas + " drenados=" + m.c(Contador.DRENADOS));
            }
            if (eVoltou.get()) {
                eSegue.viol("o pedido em execucao foi acordado");
            }
            // pedido novo depois
            long t0 = System.nanoTime();
            Thread nova = fora("fora-nova", () -> {
                try {
                    m.jogo.loadChunk(2, 0, null);
                } finally {
                    m.guarda.terminei();
                }
            });
            nova.join(10_000);
            long msNova = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            if (nova.isAlive() || msNova > 2000 || m.e(rebaixar ? Executa.CONTAR : Executa.PARADA) != 1) {
                novoNaoEspera.viol("nova viva=" + nova.isAlive() + " " + msNova + " ms " + m.porta.contadores().foto());
            }
            solta.countDown();
            e.join(10_000);
            if (!eVoltou.get() || m.jogo.publicacoes(0, 0) != 1 || !PRINC.equals(m.jogo.quemPublicou.get(ke)) || m.e(Executa.ENTREGUE) != 1) {
                eSegue.viol("E voltou=" + eVoltou.get() + " pubs=" + m.jogo.publicacoes(0, 0) + " por " + m.jogo.quemPublicou.get(ke));
            }
            for (int i = 1; i <= nM; i++) {
                boolean preCarregado = i % 3 == 0;
                String quem = m.jogo.quemPublicou.get(JogoFalso.k(1, i));
                if (preCarregado) {
                    if (m.jogo.publicacoes(1, i) != 1 || !nomeEs.equals(quem) || recebeu.get(i) != m.jogo.mapa.get(JogoFalso.k(1, i))) {
                        releMapa.viol("chunk (1," + i + ") " + m.jogo.publicacoes(1, i) + " publicacao(oes), por " + quem
                                + "; quem voltou recebeu o do mapa=" + (recebeu.get(i) != null && recebeu.get(i) == m.jogo.mapa.get(JogoFalso.k(1, i))));
                    }
                } else if (m.jogo.publicacoes(1, i) != 1 || !("fora-" + i).equals(quem) || recebeu.get(i) != m.jogo.mapa.get(JogoFalso.k(1, i))) {
                    voltaGuarda.viol("chunk (1," + i + ") " + m.jogo.publicacoes(1, i) + " por " + quem);
                }
            }
            if (m.guarda.passagens.get() != nM || m.c(Contador.VOLTAS_PELA_GUARDA) != nM || m.jogo.travasNossasVistas.get() != 0) {
                voltaGuarda.viol("passagens=" + m.guarda.passagens.get() + " voltas=" + m.c(Contador.VOLTAS_PELA_GUARDA)
                        + " travas=" + m.jogo.travasNossasVistas.get());
            }
            p.fim();
        }
        VIGIA.desarmar();
        ck.relatar();
    }

    /** Parada ou rebaixamento caindo no meio de uma carga continua: ninguem fica preso, cada pedido sai uma vez. */
    static void corridaParadaRebaixa(boolean rebaixar, int rodadas, int nT, int porThread, long pausaUs, int atrasoMaxUs, int mundosExtras, String rotulo) throws Exception {
        Chk ck = new Chk((rebaixar ? "rebaixamento no meio da carga" : "parada no meio da carga") + rotulo);
        VIGIA.armar(ck.cenario, lim(400));
        Item preso = ck.item("ninguem fica preso: todas as threads terminam (a janela entre a decisao e o offer esta fechada)");
        Item dupla = ck.item("cada carga uma vez so, na principal ou na propria thread");
        Item contas = ck.item("entregues = drenados + acordados (cada pedido entregue saiu uma vez so)");
        Item guarda = ck.item("toda volta pela guarda do B (passagens = voltas) e nenhuma trava nossa");
        Item fim = ck.item("fila e registro vazios no fim");
        Item sg = ck.item("toda volta passa pela guarda do B (a thread passou antes de carregar)");
        Item nf = ck.item("carga de volta nunca com a fase (falsa) do B aberta");
        Random rnd = new Random(31);
        long esperaramFase = 0;
        for (int r = 0; r < rodadas; r++) {
            VIGIA.armar(ck.cenario + " (rodada " + r + ")", lim(60));
            M m = new M(Modo.PRINCIPAL, new Parametros(5000, 600_000, 60_000, false, true, true));
            // mundos a mais, todos vazios, varridos depois do 1o: alargam a janela entre o fim da varredura do mundo 0 e a escrita
            // da bandeira (se alguem escrevesse a bandeira depois da varredura, um pedido que entra ai ficaria sem ser visto)
            for (int i = 0; i < mundosExtras; i++) {
                m.portas.novoMundo("extra" + i, Modo.PRINCIPAL, m.porta.parametros(), m.guarda, (x, z) -> null);
            }
            m.portas.fimDoPrimeiroTick();
            m.jogo.conferirACada = 4;
            m.jogo.sincronizadoresACada = 16;
            m.jogo.ouvinte = k -> m.conferirGuarda(sg, nf, k);
            PrincipalBat p = new PrincipalBat(m);
            p.pausaMaxNs = TimeUnit.MICROSECONDS.toNanos(pausaUs);
            p.pausaUm = 1;
            // depois da bandeira (ou do rebaixamento) a principal nao drena mais: o que ficou na fila so sai se for acordado
            p.semDreno = rebaixar ? () -> m.porta.modo() == Modo.CONTAR : () -> m.portas.paradaEmCurso();
            p.ligar();
            List<Thread> ts = new ArrayList<>();
            for (int i = 0; i < nT; i++) {
                int q = i;
                ts.add(new Thread(() -> {
                    for (int z = 0; z < porThread; z++) {
                        try {
                            m.jogo.loadChunk(q, z, null);
                        } finally {
                            m.guarda.terminei();
                        }
                    }
                }, "fora-" + i));
            }
            for (Thread t : ts) {
                t.setDaemon(true);
                t.start();
            }
            LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(100 + rnd.nextInt(atrasoMaxUs)));
            // em metade das rodadas a fase (falsa) do B esta aberta quando a bandeira cai: os acordados tem de esperar a fase
            // fechar na guarda antes de carregar (sem isso a checagem "nunca com a fase aberta" seria vazia)
            boolean comFase = (r & 1) == 0;
            if (comFase) {
                m.guarda.abrir();
            }
            if (rebaixar) {
                m.porta.rebaixar(Modo.CONTAR, "bateria");
            } else {
                m.portas.levantarParada();
            }
            if (comFase) {
                esperarAte(() -> m.guarda.esperaram.get() > 0, 30);
                m.guarda.fechar();
            }
            esperaramFase += m.guarda.esperaram.get();
            for (Thread t : ts) {
                t.join(dose.equals("mutacao") ? 8_000 : 30_000);
                if (t.isAlive()) {
                    preso.viol("a thread " + t.getName() + " ficou presa depois de " + (rebaixar ? "rebaixar" : "parada"));
                }
            }
            p.fim();
            for (int i = 0; i < nT; i++) {
                for (int z = 0; z < porThread; z++) {
                    String q = m.jogo.quemPublicou.get(JogoFalso.k(i, z));
                    if (m.jogo.publicacoes(i, z) != 1 || !(PRINC.equals(q) || ("fora-" + i).equals(q))) {
                        dupla.viol("chunk (" + i + "," + z + ") publicacoes=" + m.jogo.publicacoes(i, z) + " por " + q);
                    }
                }
            }
            long acordados = rebaixar ? m.c(Contador.ACORDADOS_REBAIXAMENTO) : m.c(Contador.ACORDADOS_PARADA);
            long voltas = rebaixar ? m.e(Executa.VOLTA_REBAIXOU) : m.e(Executa.VOLTA_PARADA);
            if (m.c(Contador.ENTREGUES) != m.c(Contador.DRENADOS) + acordados || voltas != acordados) {
                contas.viol("rodada " + r + ": " + m.porta.contadores().foto());
            }
            if (m.guarda.passagens.get() != m.c(Contador.VOLTAS_PELA_GUARDA) || m.c(Contador.VOLTAS_PELA_GUARDA) != acordados
                    || m.jogo.travasNossasVistas.get() != 0) {
                guarda.viol("rodada " + r + " passagens=" + m.guarda.passagens.get() + " voltas=" + m.c(Contador.VOLTAS_PELA_GUARDA)
                        + " acordados=" + acordados + " travas=" + m.jogo.travasNossasVistas.get());
            }
            if (m.porta.tamanhoFila() != 0 || m.porta.tamanhoRegistro() != 0) {
                fim.viol("fila=" + m.porta.tamanhoFila() + " registro=" + m.porta.tamanhoRegistro());
            }
        }
        VIGIA.desarmar();
        ck.exigir("a fase do B foi exercitada: alguma volta esperou a fase fechar na guarda (a checagem da fase nao e vazia)",
                esperaramFase > 0, "esperaram=" + esperaramFase);
        ck.relatar();
    }

    // ------------------------------------------------------------------------------------------------ 6. cancelamento

    static void cancelamento(int rodadas, int nT, int porThread) throws Exception {
        Chk ck = new Chk("cancelamento");
        VIGIA.armar(ck.cenario, lim(300));
        Item consist = ck.item("cancelar acerta (pedido assincrono): devolveu 1 <=> quem pediu recebeu null e nada foi publicado; senao 1 carga");
        Item sincNunca = ck.item("pedido sincrono nunca e cancelado: cancelar devolve 0, quem pediu recebe o objeto do mapa, 1 carga");
        Item contagem = ck.item("soma dos cancelar = CANCELADOS = Executa.CANCELADO = pedidos que voltaram null");
        Item durante = ck.item("cancelar durante a carga (em execucao) devolve 0 e a carga termina 1 vez");
        long canceladosTotal = 0;
        for (int r = 0; r < rodadas; r++) {
            VIGIA.armar(ck.cenario + " (rodada " + r + ")", lim(120));
            M m = new M(Modo.PRINCIPAL, new Parametros(5000, 600_000, 60_000, false, true, true));
            m.portas.fimDoPrimeiroTick();
            m.jogo.conferirACada = 8;
            PrincipalBat p = new PrincipalBat(m);
            p.pausaMaxNs = TimeUnit.MICROSECONDS.toNanos(200);
            p.pausaUm = 1;
            p.ligar();
            AtomicIntegerArray nulos = new AtomicIntegerArray(nT * porThread);
            AtomicIntegerArray cancelou = new AtomicIntegerArray(nT * porThread);
            AtomicBoolean fim = new AtomicBoolean();
            List<Thread> ts = new ArrayList<>();
            for (int i = 0; i < nT; i++) {
                int q = i;
                boolean assinc = (q & 1) == 0;            // threads pares: assincrono (chunk no disco, com runnable)
                for (int z = 0; z < porThread; z++) {
                    if (assinc) {
                        m.jogo.disco.add(JogoFalso.k(q, z));
                    }
                }
                ts.add(new Thread(() -> {
                    for (int z = 0; z < porThread; z++) {
                        JogoFalso.Chunk ch = m.jogo.loadChunk(q, z, assinc ? () -> { } : null);
                        if (ch == null) {
                            nulos.set(q * porThread + z, 1);
                        }
                    }
                }, "fora-" + i));
            }
            Thread canc = new Thread(() -> {
                Random rr = new Random(5);
                while (!fim.get()) {
                    int q = rr.nextInt(nT);
                    int z = rr.nextInt(porThread);
                    if (m.porta.cancelar(q, z) == 1) {
                        cancelou.incrementAndGet(q * porThread + z);
                    }
                }
            }, "canceladora");
            canc.setDaemon(true);
            for (Thread t : ts) {
                t.setDaemon(true);
                t.start();
            }
            canc.start();
            juntar(ts);
            fim.set(true);
            canc.join(10_000);
            long somaCancel = 0;
            long somaNulos = 0;
            for (int i = 0; i < nT * porThread; i++) {
                int q = i / porThread;
                int z = i % porThread;
                int pubs = m.jogo.publicacoes(q, z);
                boolean n = nulos.get(i) == 1;
                int c = cancelou.get(i);
                somaCancel += c;
                somaNulos += nulos.get(i);
                if ((q & 1) == 1) {
                    if (c != 0 || n || pubs != 1) {
                        sincNunca.viol("chunk (" + q + "," + z + ") sincrono: cancelou=" + c + " nulo=" + n + " publicacoes=" + pubs);
                    }
                } else if (c > 1 || (c == 1) != n || pubs != (n ? 0 : 1)) {
                    consist.viol("chunk (" + q + "," + z + ") cancelou=" + c + " nulo=" + n + " publicacoes=" + pubs);
                }
            }
            if (somaCancel != somaNulos || m.c(Contador.CANCELADOS) != somaCancel || m.e(Executa.CANCELADO) != somaCancel) {
                contagem.viol("cancelar=" + somaCancel + " nulos=" + somaNulos + " " + m.porta.contadores().foto());
            }
            canceladosTotal += somaCancel;
            p.fim();
        }
        ck.exigir("o cancelamento foi exercitado (algum pedido assincrono cancelado)", canceladosTotal > 0, "cancelados=" + canceladosTotal);
        // durante: a principal presa numa carga em execucao; cancelar nao a acorda nem a cancela
        for (int r = 0; r < rodadas * 3; r++) {
            VIGIA.armar(ck.cenario + " (durante, rodada " + r + ")", lim(60));
            M m = new M(Modo.PRINCIPAL, new Parametros(5000, 600_000, 60_000, false, true, true));
            m.portas.fimDoPrimeiroTick();
            CountDownLatch emE = new CountDownLatch(1);
            CountDownLatch solta = new CountDownLatch(1);
            long ke = JogoFalso.k(40, 40);
            m.jogo.ouvinte = k -> {
                if (k == ke) {
                    emE.countDown();
                    try {
                        solta.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            PrincipalBat p = new PrincipalBat(m);
            p.ligar();
            m.jogo.disco.add(ke);                              // assincrono: o unico tipo que cancelar larga (senao o teste seria vazio)
            Thread e = fora("fora-E", () -> m.jogo.loadChunk(40, 40, () -> { }));
            emE.await();
            int d1 = m.porta.cancelar(40, 40);
            int d2 = m.porta.cancelar(40, 40);
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
            boolean vivo = e.isAlive();
            solta.countDown();
            e.join(10_000);
            if (d1 != 0 || d2 != 0 || !vivo || m.jogo.publicacoes(40, 40) != 1 || m.e(Executa.CANCELADO) != 0) {
                durante.viol("d1=" + d1 + " d2=" + d2 + " vivo=" + vivo + " pubs=" + m.jogo.publicacoes(40, 40) + " " + m.porta.contadores().foto());
            }
            p.fim();
        }
        VIGIA.desarmar();
        ck.relatar();
    }


    // ------------------------------------------------------------------------------------------------ 7. remocao condicional

    /** O finally de um bilhete nunca tira do registro a entrada que nao e a dele (a entrada foi trocada por outra). */
    static void remocaoCondicional(int vezes) {
        Chk ck = new Chk("remocao condicional");
        for (Modo modo : Modo.values()) {
            M m = new M(modo, new Parametros(5000, 600_000, 60_000, false, true, true));
            m.portas.fimDoPrimeiroTick();
            m.quem.definirPrincipal(Thread.currentThread());
            m.jogo.principal = Thread.currentThread();
            for (int i = 0; i < vezes; i++) {
                int x = 700 + i;
                hoshiestar.j21.porta.Bilhete b1 = m.porta.entrada(x, 1, true);       // E1 "pedido" desta thread
                hoshiestar.j21.porta.Entrada e1 = m.porta.entradaDe(x, 1);
                m.porta.pronto(x, 1);                                                // E1 "pronto" (ainda no registro: o finally nao rodou)
                hoshiestar.j21.porta.Bilhete b2 = m.porta.entrada(x, 1, true);       // pedido novo da mesma thread: E2 troca E1
                hoshiestar.j21.porta.Entrada e2 = m.porta.entradaDe(x, 1);
                m.porta.saida(b1);                                                   // saida fora de ordem: nao pode tirar E2
                hoshiestar.j21.porta.Entrada depois = m.porta.entradaDe(x, 1);
                ck.exigir("saida de um bilhete nao tira a entrada trocada (modo " + modo + "): so remove se ainda for a dele",
                        e1 != null && e2 != null && e2 != e1 && depois == e2, "e2=" + e2 + " depois=" + depois);
                m.porta.saida(b2);
                ck.exigir("a saida do bilhete dono tira a propria entrada (modo " + modo + ")", m.porta.entradaDe(x, 1) == null,
                        "ficou " + m.porta.entradaDe(x, 1));
            }
        }
        ck.relatar();
    }

    // ------------------------------------------------------------------------------------------------ 8. parada/rebaixamento depois de a principal pegar

    /**
     * A thread enfileirou e a principal ja pegou o pedido (EM_EXECUCAO) ANTES de a thread reler a bandeira (ou o modo):
     * a releitura nao pode "acordar" um pedido que ja comecou (nada de carga dupla; a thread espera a principal).
     */
    static void paradaDepoisDoPegar(int rodadas) throws Exception {
        Chk ck = new Chk("parada/rebaixamento depois do pegar");
        VIGIA.armar(ck.cenario, lim(120));
        Item unica = ck.item("pedido ja EM_EXECUCAO nao e acordado pela releitura: 1 carga, na principal, a thread espera o fim");
        for (int lado = 0; lado < 2; lado++) {
            for (int r = 0; r < rodadas; r++) {
                VIGIA.armar(ck.cenario + " (rodada " + r + ")", lim(60));
                M m = new M(lado == 0 ? Modo.PRINCIPAL : Modo.CORRIGIR, new Parametros(5000, 600_000, 60_000, false, true, true));
                m.portas.fimDoPrimeiroTick();
                CountDownLatch emE = new CountDownLatch(1);
                CountDownLatch solta = new CountDownLatch(1);
                long ke = JogoFalso.k(0, 0);
                m.jogo.ouvinte = k -> {
                    if (k == ke) {
                        emE.countDown();
                        try {
                            solta.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                };
                final int ladoF = lado;
                m.portas.definirGancho((ponto, mundo, x, z) -> {
                    if (ponto == hoshiestar.j21.porta.GanchoTeste.Ponto.VAI_VOLTAR) {
                        GuardaBat.VOLTANDO.set(Boolean.TRUE);
                    } else if (ponto == hoshiestar.j21.porta.GanchoTeste.Ponto.ENFILEIROU) {
                        try {
                            emE.await(10, TimeUnit.SECONDS);            // a principal ja pegou o pedido e esta dentro do jogo
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        if (ladoF == 0) {
                            m.portas.levantarParada();
                        } else {
                            m.porta.rebaixar(Modo.CONTAR, "bateria");
                        }
                    }
                });
                PrincipalBat p = new PrincipalBat(m);
                p.ligar();
                AtomicBoolean voltou = new AtomicBoolean();
                Thread t = fora("fora-E", () -> {
                    try {
                        m.jogo.loadChunk(0, 0, null);
                    } finally {
                        m.guarda.terminei();
                        voltou.set(true);
                    }
                });
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
                boolean esperando = !voltou.get();
                solta.countDown();
                t.join(10_000);
                boolean ok = esperando && !t.isAlive() && m.jogo.publicacoes(0, 0) == 1 && PRINC.equals(m.jogo.quemPublicou.get(ke))
                        && m.c(Contador.ACORDADOS_PARADA) == 0 && m.c(Contador.ACORDADOS_REBAIXAMENTO) == 0 && m.e(Executa.ENTREGUE) == 1
                        && m.c(Contador.VOLTAS_PELA_GUARDA) == 0;
                if (!ok) {
                    unica.viol((lado == 0 ? "parada" : "rebaixamento") + ": esperando=" + esperando + " viva=" + t.isAlive() + " pubs="
                            + m.jogo.publicacoes(0, 0) + " " + m.porta.contadores().foto());
                }
                p.fim();
            }
        }
        VIGIA.desarmar();
        ck.relatar();
    }

    // ------------------------------------------------------------------------------------------------ main

    public static void main(String[] args) throws Exception {
        for (String a : args) {
            switch (a) {
                case "--completo":
                    dose = "completo";
                    alvo = 1_000_000;
                    fator = 20;
                    break;
                case "--mutacao":
                    dose = "mutacao";
                    alvo = 12_000;
                    fator = 1;
                    break;
                case "--rapido":
                    dose = "rapido";
                    break;
                default:
                    if (a.startsWith("--so=")) {
                        so.addAll(java.util.Arrays.asList(a.substring(5).split(",")));
                        break;
                    }
                    System.err.println("opcao desconhecida: " + a);
                    System.exit(2);
            }
        }
        long t0 = System.nanoTime();
        System.out.println("[bateria] java " + Runtime.version() + ", dose " + dose + ", alvo " + alvo + " pedidos por configuracao de carga");
        if (quer("carga")) {
            for (int nT : new int[] {1, 2, 4, 8}) {
                carga(Modo.PRINCIPAL, nT, false, alvo);
            }
            carga(Modo.CORRIGIR, 4, false, alvo);
            carga(Modo.CORRIGIR, 8, false, alvo / 2);
            carga(Modo.CONTAR, 4, false, alvo / 2);
            carga(Modo.PRINCIPAL, 4, true, Math.max(4000, alvo / 8));
        }
        if (quer("cruzado")) {
            cruzadoEmMassa(20 * fator);
        }
        if (quer("prazo")) {
            prazoTickLongo(6, 40 * fator);
        }
        if (quer("recuo")) {
            recuo(6, 8);
        }
        if (quer("fila")) {
            filaParadaRebaixa(false, 4 * fator, 12);
            filaParadaRebaixa(true, 4 * fator, 12);
        }
        if (quer("corrida")) {
            corridaParadaRebaixa(false, 6 * fator, 6, 150, 300, 4000, 0, "");
            corridaParadaRebaixa(true, 6 * fator, 6, 150, 300, 4000, 0, "");
            // martelada: muitas rodadas curtas, a bandeira cai no meio de pedidos que chegam sem parar (janela da varredura)
            corridaParadaRebaixa(false, 60 * fator, 8, 40, 0, 1500, 1500, " (martelada, 1500 mundos varridos)");
            corridaParadaRebaixa(true, 30 * fator, 8, 40, 0, 1500, 0, " (martelada)");
        }
        if (quer("pegar")) {
            paradaDepoisDoPegar(3 * fator);
        }
        if (quer("remocao")) {
            remocaoCondicional(20);
        }
        if (quer("cancela")) {
            cancelamento(3 * fator, 4, 200);
        }
        System.out.println("[bateria] " + oks + " ok, " + falhas + " falha(s), " + TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - t0) + " s");
        System.out.println(falhas == 0 ? "[bateria] RESULTADO: passou" : "[bateria] RESULTADO: FALHOU");
        System.exit(falhas == 0 ? 0 : 1);
    }
}
