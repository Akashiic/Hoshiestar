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
package hoshiestar.porta;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Degrau C, passo 2: a coreografia das threads de fora que pedem carga de chunk (secao 14, item 4). Um cenario por vez.
 * Tudo com tempo limite: a thread de fora so segura o que pegou ate {@code ms}, e um vigia interrompe a thread de fora se
 * ela passar do prazo ({@code ms + 10 s}; no {@code laco} o prazo cresce com n, veja {@link #prazoVigiaMs}); a principal nunca espera sem prazo, EXCETO a espera por monitor ({@code synchronized}
 * nao tem prazo em Java): ali o unico limite e o da thread de fora (a espera acaba quando ela solta, ou quando o vigia a
 * interrompe, se a carga dela estiver numa espera que aceita interrupcao). Carga presa numa chamada que nao aceita
 * interrupcao deixa a principal presa: e justamente o caso que a porta tem de evitar, e fica "nao verificado" ate ela existir.
 *
 * <p>Tipos: {@code sem_trava}; {@code monitor} e {@code monitor_pm} (a thread de fora segura um {@code synchronized} que a
 * principal quer; {@code monitor_pm} usa o gerenciador de plugins, excecao (b)); {@code trava} (um {@code ReentrantLock});
 * {@code future} (a principal fica presa em {@code Future.get(limite)} esperando a thread de fora); {@code laco} (a thread de
 * fora pede {@code n} cargas seguidas, em chunks vizinhos: o gatilho do "prazo vencendo com a fase do B rodando", que so faz
 * sentido com a porta). {@link Carga} e o que o jogo executa. Nao cita o Minecraft.
 */
public final class InjecaoThreads {

    public static final long TETO_MS = 20000L;
    public static final String[] TIPOS = {"sem_trava", "monitor", "monitor_pm", "trava", "future", "laco"};

    /** A carga de chunk que a thread de fora pede (o jogo a implementa). Devolve um texto curto do resultado. */
    public interface Carga {
        String carregar(int dim, int cx, int cz) throws Exception;
    }

    /** Folga do vigia depois de {@code ms}; so os testes isolados mudam. */
    static volatile long folgaVigiaMs = 10000L;
    /** Tempo que o vigia concede a cada carga do 'laco', alem do {@code ms} de espera entre cargas; so os testes isolados mudam. */
    static volatile long tetoPorCargaMs = 2000L;
    /** Teto absoluto do prazo do vigia (ms): nenhum cenario, por maior que seja n, fica sem vigia por mais que isso. */
    public static final long TETO_VIGIA_MS = 600000L;

    /**
     * Prazo do vigia. Tipos de uma carga so: {@code ms + folga}. {@code laco}: {@code n x (ms + teto por carga) + folga}, limitado a
     * {@link #TETO_VIGIA_MS} (10 min); o prazo cresce com n para o laco longo nao ser cortado calado, e o teto absoluto o impede de ficar sem vigia.
     */
    static long prazoVigiaMs(String tipo, int n, long ms) {
        long p = tipo.equals("laco") ? n * (ms + tetoPorCargaMs) + folgaVigiaMs : ms + folgaVigiaMs;
        return Math.min(p, Math.max(TETO_VIGIA_MS, ms + folgaVigiaMs));
    }

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static volatile Cenario atual;

    private InjecaoThreads() {
    }

    /** Um cenario em andamento. */
    public static final class Cenario {
        final String tipo;
        final Carga carga;
        final int dim, cx, cz, n;
        final long ms, limite;
        final String prefixo;
        final Object monitor;
        final ReentrantLock trava = new ReentrantLock();
        volatile Thread fora;
        volatile boolean segurando;
        volatile boolean acabou;
        volatile long principalEsperouMs = -1;
        volatile String resultado = "ainda nao";
        /** Cargas ja pedidas pelo 'laco'. */
        volatile int feitas;
        /** -1 = nao foi cortado; senao, quantas cargas o laco tinha feito quando o vigia o interrompeu antes do fim. */
        volatile int cortadoApos = -1;
        final AtomicBoolean passoDaPrincipal = new AtomicBoolean();

        Cenario(String tipo, Carga carga, int dim, int cx, int cz, long ms, long limite, int n, String prefixo, Object monitor) {
            this.tipo = tipo;
            this.carga = carga;
            this.dim = dim;
            this.cx = cx;
            this.cz = cz;
            this.ms = ms;
            this.limite = limite;
            this.n = n;
            this.prefixo = prefixo;
            this.monitor = monitor;
        }

        public boolean acabou() {
            return acabou;
        }

        public boolean segurando() {
            return segurando;
        }

        public long principalEsperouMs() {
            return principalEsperouMs;
        }

        public String resultado() {
            return resultado;
        }

        String texto() {
            return "cenario de thread '" + tipo + "' em mundo " + dim + " chunk (" + cx + ", " + cz + "): "
                    + (acabou ? "acabou" : segurando ? "thread de fora segurando" : "em andamento") + "; principal esperou "
                    + (principalEsperouMs < 0 ? "(ainda nao)" : principalEsperouMs + " ms") + "; resultado: " + resultado
                    + (cortadoApos >= 0 ? "; cortado pelo vigia apos " + cortadoApos + " de " + n : "");
        }
    }

    static String descrever() {
        Cenario c = atual;
        return c == null ? null : c.texto();
    }

    static void limpar() {
        Cenario c = atual;
        atual = null;
        if (c != null) {
            Thread t = c.fora;
            if (t != null) {
                t.interrupt();
            }
        }
    }

    public static Cenario atual() {
        return atual;
    }

    /**
     * Inicia um cenario (thread comum: quem chama so anota; a thread de fora nasce aqui). Devolve a recusa ou null.
     * {@code ms}: quanto a thread de fora segura (monitor/trava), trabalha depois da carga (future) ou espera entre cargas (laco).
     * {@code limite}: o prazo de {@code tryLock} e de {@code Future.get} da principal.
     */
    public static synchronized String iniciar(String tipo, Carga carga, int dim, int cx, int cz, long ms, long limite, int n, String prefixoDaThread,
            Object monitorExterno) {
        if (!InjecaoPorta.TESTE) {
            return "injetar so existe com -D" + InjecaoPorta.PROPRIEDADE + "=true";
        }
        boolean conhecido = false;
        for (String t : TIPOS) {
            conhecido |= t.equals(tipo);
        }
        if (!conhecido) {
            return "tipo de thread desconhecido: " + tipo;
        }
        if (ms < 0 || ms > TETO_MS || limite < 1 || limite > TETO_MS || n < 1 || n > 1000) {
            return "ms e limite vao de 0/1 a " + TETO_MS + "; n de 1 a 1000";
        }
        Cenario velho = atual;
        if (velho != null && !velho.acabou) {
            return "ja ha um cenario de thread em andamento (" + velho.tipo + "); espere acabar ou use 'injetar limpar'";
        }
        Object mon = tipo.equals("monitor_pm") ? monitorExterno : new Object();
        if (tipo.equals("monitor_pm") && mon == null) {
            return "sem gerenciador de plugins para segurar";
        }
        final Cenario c = new Cenario(tipo, carga, dim, cx, cz, ms, limite, n, prefixoDaThread == null ? "porta-teste-fora-" : prefixoDaThread, mon);
        atual = c;
        InjecaoPorta.contar("thread." + tipo + ".iniciou");
        if (tipo.equals("future")) {
            return null; // quem age e a principal, no proximo tick (passoDaPrincipal)
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                corpoDaThreadDeFora(c);
            }
        }, c.prefixo + SEQ.incrementAndGet());
        t.setDaemon(true);
        c.fora = t;
        t.start();
        Thread vigia = new Thread(new Runnable() {
            @Override
            public void run() {
                vigiar(c);
            }
        }, "porta-teste-vigia-" + SEQ.incrementAndGet());
        vigia.setDaemon(true);
        vigia.start();
        return null;
    }

    private static void vigiar(Cenario c) {
        try {
            Thread.sleep(prazoVigiaMs(c.tipo, c.n, c.ms));
        } catch (InterruptedException e) {
            return;
        }
        Thread t = c.fora;
        if (!c.acabou && t != null) {
            int k = c.feitas;
            if (c.tipo.equals("laco") && k < c.n) {
                c.cortadoApos = k;
                InjecaoPorta.contar("thread.vigia_cortou_laco");
            }
            InjecaoPorta.contar("thread.vigia_interrompeu");
            InjecaoPorta.registrar("vigia: a thread de fora '" + t.getName() + "' passou do prazo; interrompida"
                    + (c.cortadoApos >= 0 ? " (laco cortado apos " + k + " de " + c.n + ")" : ""));
            t.interrupt();
        }
    }

    private static void pedir(Cenario c, int cx) {
        try {
            String r = c.carga.carregar(c.dim, cx, c.cz);
            c.resultado = r;
            InjecaoPorta.contar("thread.carga_pedida");
            InjecaoPorta.registrar("thread de fora pediu a carga de (" + cx + ", " + c.cz + ") no mundo " + c.dim + ": " + r);
        } catch (Throwable t) {
            if (t instanceof InterruptedException) {
                Thread.currentThread().interrupt(); // o vigia interrompeu: o laco e o resto veem o sinal
            }
            c.resultado = "excecao " + t;
            InjecaoPorta.contar("thread.carga_falhou");
            InjecaoPorta.registrar("a carga pedida pela thread de fora lancou: " + t);
        }
    }

    private static boolean dormir(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            InjecaoPorta.registrar("thread de fora interrompida enquanto segurava");
            return false;
        }
    }

    private static void corpoDaThreadDeFora(Cenario c) {
        try {
            if (c.tipo.equals("sem_trava")) {
                pedir(c, c.cx);
            } else if (c.tipo.equals("laco")) {
                for (int i = 0; i < c.n && atual == c && !Thread.currentThread().isInterrupted(); i++) {
                    pedir(c, c.cx + i);
                    c.feitas = i + 1;
                    if (c.ms > 0 && !dormir(c.ms)) {
                        break;
                    }
                }
            } else if (c.tipo.equals("trava")) {
                c.trava.lock();
                try {
                    c.segurando = true;
                    InjecaoPorta.registrar("thread de fora segura o ReentrantLock que a principal vai querer (ate " + c.ms + " ms)");
                    pedir(c, c.cx);
                    dormir(c.ms);
                } finally {
                    c.segurando = false;
                    c.trava.unlock();
                }
            } else { // monitor, monitor_pm
                synchronized (c.monitor) {
                    c.segurando = true;
                    InjecaoPorta.registrar("thread de fora segura o monitor " + (c.tipo.equals("monitor_pm") ? "do gerenciador de plugins" : "de teste")
                            + " que a principal vai querer (ate " + c.ms + " ms)");
                    pedir(c, c.cx);
                    dormir(c.ms);
                    c.segurando = false;
                }
            }
        } finally {
            c.segurando = false;
            c.acabou = true;
        }
    }

    /**
     * Chamado pela thread PRINCIPAL no comeco de cada tick (barato: uma leitura quando nao ha cenario). Faz a parte da
     * principal do cenario, uma vez: querer o monitor/trava que a thread de fora segura, ou ficar presa em
     * {@code Future.get(limite)}. Devolve quanto esperou em ms (-1 = nada a fazer neste tick).
     */
    public static long passoDaPrincipal() {
        Cenario c = atual;
        if (c == null || c.acabou && !c.tipo.equals("future")) {
            return -1;
        }
        String t = c.tipo;
        if (t.equals("monitor") || t.equals("monitor_pm")) {
            if (!c.segurando || !c.passoDaPrincipal.compareAndSet(false, true)) {
                return -1;
            }
            long t0 = System.nanoTime();
            synchronized (c.monitor) {
                c.principalEsperouMs = (System.nanoTime() - t0) / 1000000L;
            }
            InjecaoPorta.contar("thread.principal_esperou_monitor");
            InjecaoPorta.registrar("a thread principal quis o monitor e esperou " + c.principalEsperouMs + " ms (a de fora o segurava)");
            return c.principalEsperouMs;
        }
        if (t.equals("trava")) {
            if (!c.segurando || !c.passoDaPrincipal.compareAndSet(false, true)) {
                return -1;
            }
            long t0 = System.nanoTime();
            boolean pegou = false;
            try {
                pegou = c.trava.tryLock(c.limite, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            c.principalEsperouMs = (System.nanoTime() - t0) / 1000000L;
            if (pegou) {
                c.trava.unlock();
                InjecaoPorta.contar("thread.principal_pegou_trava");
            } else {
                InjecaoPorta.contar("thread.principal_estourou_trava");
            }
            InjecaoPorta.registrar("a thread principal quis o ReentrantLock: " + (pegou ? "pegou" : "ESTOUROU o prazo de " + c.limite + " ms") + " depois de " + c.principalEsperouMs + " ms");
            return c.principalEsperouMs;
        }
        if (t.equals("future")) {
            if (!c.passoDaPrincipal.compareAndSet(false, true)) {
                return -1;
            }
            return esperarFuture(c);
        }
        return -1;
    }

    private static long esperarFuture(final Cenario c) {
        ExecutorService ex = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread th = new Thread(r, c.prefixo + SEQ.incrementAndGet());
                th.setDaemon(true);
                c.fora = th;
                return th;
            }
        });
        long t0 = System.nanoTime();
        Future<String> f = ex.submit(new java.util.concurrent.Callable<String>() {
            @Override
            public String call() throws Exception {
                String r = c.carga.carregar(c.dim, c.cx, c.cz);
                InjecaoPorta.registrar("thread de fora (a que a principal espera) pediu a carga de (" + c.cx + ", " + c.cz + "): " + r);
                if (c.ms > 0) {
                    Thread.sleep(c.ms);
                }
                return r;
            }
        });
        InjecaoPorta.registrar("a thread principal fica presa em Future.get(" + c.limite + " ms) esperando a thread de fora");
        try {
            c.resultado = f.get(c.limite, TimeUnit.MILLISECONDS);
            InjecaoPorta.contar("thread.future_voltou");
        } catch (TimeoutException e) {
            f.cancel(true);
            c.resultado = "ESTOUROU o prazo de " + c.limite + " ms";
            InjecaoPorta.contar("thread.future_estourou");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            c.resultado = "principal interrompida";
            InjecaoPorta.contar("thread.future_interrompido");
        } catch (Exception e) {
            c.resultado = "a carga lancou: " + e;
            InjecaoPorta.contar("thread.future_falhou");
        } finally {
            ex.shutdownNow();
        }
        c.principalEsperouMs = (System.nanoTime() - t0) / 1000000L;
        c.acabou = true;
        InjecaoPorta.registrar("a thread principal saiu do Future.get depois de " + c.principalEsperouMs + " ms: " + c.resultado);
        return c.principalEsperouMs;
    }
}
