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

/**
 * Relogio monotono da porta (nanossegundos). Usado no recuo e na janela dos 3 erros. A espera em fatias usa o tempo real
 * da JVM ({@code CountDownLatch.await}), nao este relogio. Padrao: {@link #SISTEMA}.
 */
public interface Relogio {

    /** Relogio da JVM ({@code System.nanoTime}). */
    Relogio SISTEMA = System::nanoTime;

    /** Agora, em nanossegundos, monotono. */
    long nanos();
}
