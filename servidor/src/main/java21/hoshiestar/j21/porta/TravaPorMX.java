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
package hoshiestar.j21.porta;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;

/**
 * "Segura trava?" pelo {@link ThreadMXBean} (regra A10; docs/13 §3.2, §3.3). So MONITORES:
 * {@code getThreadInfo(long[], true, false)}; pedir os sincronizadores ({@code true, true}) faz a JVM percorrer o heap
 * (1,5 s com 3,2 GB) e marcaria toda thread de {@code ThreadPoolExecutor} (o {@code Worker} e um sincronizador).
 * O que fica sem cobertura: {@code ReentrantLock}, trava de leitura e escrita, semaforo, condicao (risco 15).
 */
public final class TravaPorMX implements SeguraTrava {

    private final ThreadMXBean mx = ManagementFactory.getThreadMXBean();
    private final QuemE quem;

    /** {@code quem} da a thread principal (para o diagnostico de trava provavel). */
    public TravaPorMX(QuemE quem) {
        this.quem = quem;
    }

    @Override
    public boolean seguraMonitor() {
        ThreadInfo[] ti = mx.getThreadInfo(new long[] {Thread.currentThread().threadId()}, true, false);
        return ti.length > 0 && ti[0] != null && ti[0].getLockedMonitors().length > 0;
    }

    @Override
    public boolean principalPresaPor(Thread t) {
        Thread p = quem.threadPrincipal();
        if (p == null || t == null) {
            return false;
        }
        ThreadInfo i = mx.getThreadInfo(p.threadId());
        return i != null && i.getLockOwnerId() == t.threadId();
    }
}
