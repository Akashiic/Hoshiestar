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
 * "Quem e esta thread" (docs/13 §3.2). Todas as perguntas sao sobre a THREAD ATUAL e sao chamadas por ela mesma, de
 * qualquer thread. Nao podem bloquear nem chamar a porta. Implementacao real so com JDK: {@link QuemEPadrao}.
 * A excecao (c), parada, nao esta aqui: e a bandeira de {@link Portas#levantarParada()}.
 */
public interface QuemE {

    /** A thread atual e a principal do servidor (a que roda o tick e o dreno). */
    boolean principal();

    /** Excecao (a): a thread atual e uma thread de E/S de chunks ("Chunk I/O Executor Thread..."). */
    boolean threadDeES();

    /** Excecao (b): a thread atual segura o monitor do gerenciador de plugins ({@code Thread.holdsLock}). */
    boolean seguraGerenciador();

    /** A thread principal, so para despejar a pilha dela na fatia vencida. Pode devolver null. */
    Thread threadPrincipal();
}
