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

import hoshiestar.api.Log;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Degrau C, passo 2: base das ferramentas de teste da porta ({@code hoshie porta injetar ...}). Tudo so existe com
 * {@code -Dhoshiestar.porta.teste=true} ({@link #TESTE}, lido uma vez em campo {@code static final}: desligado, o JIT dobra
 * o teste e nenhum gancho faz nada). Esta classe guarda os contadores, o registro das ultimas ocorrencias (log e
 * {@code hoshie porta estado}) e os alvos "armados" (um evento do jogo consome o alvo UMA vez por vez). Nao cita o
 * Minecraft nem o Bukkit; quem executa dentro do jogo e {@code InjecaoJogo}.
 *
 * <p>O que as ferramentas provocam e o efeito de HOJE (porta desligada): o objetivo e provar que o teste enxerga o defeito
 * que a porta vai consertar. Nada aqui conserta nada.
 */
public final class InjecaoPorta {

    /** Propriedade da JVM que liga as ferramentas de teste da porta. */
    public static final String PROPRIEDADE = "hoshiestar.porta.teste";

    /** {@code -Dhoshiestar.porta.teste=true}, lido uma vez. Falso = nenhum gancho, nenhum ouvinte, nenhuma thread. */
    public static final boolean TESTE = lerTeste();

    /** Quantas ocorrencias recentes o estado mostra. */
    static final int ANEL = 40;

    private static final Map<String, AtomicLong> CONTADORES = new ConcurrentHashMap<String, AtomicLong>();
    private static final ArrayDeque<String> RECENTES = new ArrayDeque<String>();
    private static final Map<String, Alvo> ARMADOS = new ConcurrentHashMap<String, Alvo>();

    private InjecaoPorta() {
    }

    private static boolean lerTeste() {
        try {
            return Boolean.getBoolean(PROPRIEDADE);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- contadores e registro (qualquer thread)

    public static long contar(String nome) {
        AtomicLong a = CONTADORES.get(nome);
        if (a == null) {
            AtomicLong n = new AtomicLong();
            a = CONTADORES.putIfAbsent(nome, n);
            if (a == null) {
                a = n;
            }
        }
        return a.incrementAndGet();
    }

    public static long contagem(String nome) {
        AtomicLong a = CONTADORES.get(nome);
        return a == null ? 0L : a.get();
    }

    /** Escreve no log e guarda nas ultimas ocorrencias, com o nome da thread que viu. Nunca lanca. */
    public static void registrar(String texto) {
        String linha = "[porta-teste] (thread " + Thread.currentThread().getName() + ") " + texto;
        synchronized (RECENTES) {
            if (RECENTES.size() >= ANEL) {
                RECENTES.removeFirst();
            }
            RECENTES.addLast(linha);
        }
        try {
            Log.info(linha);
        } catch (Throwable t) {
            System.out.println(linha);
        }
    }

    /** Linhas para o {@code hoshie porta estado}: contadores, alvos armados e as ultimas ocorrencias. */
    public static java.util.List<String> linhasDeEstado() {
        java.util.List<String> o = new java.util.ArrayList<String>();
        if (!TESTE) {
            return o;
        }
        o.add("injetar (teste, -D" + PROPRIEDADE + "=true): contadores " + new TreeMap<String, AtomicLong>(CONTADORES));
        for (Map.Entry<String, Alvo> e : new TreeMap<String, Alvo>(ARMADOS).entrySet()) {
            Alvo a = e.getValue();
            o.add("  armado " + e.getKey() + ": " + a.texto() + "; disparou " + contagem("disparou." + e.getKey()) + " vez(es)"
                    + (contagem("disparou." + e.getKey()) == 0 ? " (armado, nunca disparou)" : ""));
        }
        for (String r : InjecaoGravacao.descrever()) {
            o.add("  " + r);
        }
        String c = InjecaoThreads.descrever();
        if (c != null) {
            o.add("  " + c);
        }
        synchronized (RECENTES) {
            for (String s : RECENTES) {
                o.add("  " + s);
            }
        }
        return o;
    }

    /** So para os testes isolados. */
    static void zerar() {
        CONTADORES.clear();
        ARMADOS.clear();
        synchronized (RECENTES) {
            RECENTES.clear();
        }
        InjecaoGravacao.limpar();
        InjecaoThreads.limpar();
    }

    // ---- alvos armados

    /** Um alvo (mundo, chunk) que um evento do jogo consome. {@code cx}/{@code cz} = {@link #QUALQUER} casa com todos. */
    public static final class Alvo {
        public static final int QUALQUER = Integer.MIN_VALUE;
        final int dim, cx, cz;
        final AtomicInteger restantes;

        Alvo(int dim, int cx, int cz, int vezes) {
            this.dim = dim;
            this.cx = cx;
            this.cz = cz;
            this.restantes = new AtomicInteger(vezes);
        }

        boolean casa(int d, int x, int z) {
            return d == dim && (cx == QUALQUER || cx == x) && (cz == QUALQUER || cz == z);
        }

        String texto() {
            return "mundo " + dim + ", chunk (" + (cx == QUALQUER ? "*" : String.valueOf(cx)) + ", " + (cz == QUALQUER ? "*" : String.valueOf(cz))
                    + "), restam " + (restantes.get() < 0 ? "sempre" : String.valueOf(restantes.get()));
        }
    }

    /** Arma um alvo. {@code vezes} < 0 = sempre. Devolve a recusa, ou null se armou. */
    public static String armar(String nome, int dim, int cx, int cz, int vezes) {
        if (!TESTE) {
            return "injetar so existe com -D" + PROPRIEDADE + "=true";
        }
        ARMADOS.put(nome, new Alvo(dim, cx, cz, vezes == 0 ? 1 : vezes));
        contar("armou." + nome);
        return null;
    }

    /**
     * Chamado pelo evento do jogo no momento certo: verdadeiro UMA vez por vez restante (a disputa entre threads e decidida
     * por compareAndSet, e o alvo e consumido ANTES de agir: o ouvinte nao reentra em si mesmo).
     */
    public static boolean dispara(String nome, int dim, int cx, int cz) {
        if (!TESTE) {
            return false;
        }
        Alvo a = ARMADOS.get(nome);
        if (a == null || !a.casa(dim, cx, cz)) {
            return false;
        }
        for (;;) {
            int r = a.restantes.get();
            if (r == 0) {
                return false;
            }
            if (r < 0 || a.restantes.compareAndSet(r, r - 1)) {
                contar("disparou." + nome);
                return true;
            }
        }
    }

    /** O alvo com este nome (armado, ou ja consumido) cobre este chunk? Para contar os eventos que o alvo VIU, disparando ou nao. */
    public static boolean alvoCasa(String nome, int dim, int cx, int cz) {
        Alvo a = ARMADOS.get(nome);
        return a != null && a.casa(dim, cx, cz);
    }

    /** {mundo, cx, cz} do alvo armado com este nome, ou null. */
    public static int[] coordenadasDe(String nome) {
        Alvo a = ARMADOS.get(nome);
        return a == null ? null : new int[] {a.dim, a.cx, a.cz};
    }

    /** Ha alvo armado com este nome (com vezes sobrando)? Leitura barata para o ouvinte decidir se vale olhar o evento. */
    public static boolean armado(String nome) {
        Alvo a = ARMADOS.get(nome);
        return a != null && a.restantes.get() != 0;
    }

    public static void desarmarTudo() {
        ARMADOS.clear();
    }
}
