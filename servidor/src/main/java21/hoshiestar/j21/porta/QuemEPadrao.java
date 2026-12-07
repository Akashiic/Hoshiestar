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
 * "Quem e esta thread" so com JDK, com as mesmas regras do Degrau B, copiadas (nao chamadas; decisao 51d):
 * (a) nome com prefixo {@value #PREFIXO_ES} (o B: {@code FaseParalela.PREFIXO_ES_DE_CHUNKS}); (b)
 * {@code Thread.holdsLock(gerenciador)} (o B: {@code Barreira.java:824}). A principal e o gerenciador sao postos pelo
 * adaptador do passo 5 (uma vez, no boot; campos volateis).
 */
public final class QuemEPadrao implements QuemE {

    /** Prefixo do nome das threads de E/S de chunks (CIP:84). */
    public static final String PREFIXO_ES = "Chunk I/O Executor Thread";

    private volatile Thread principal;
    private volatile Object gerenciador;

    /** Sem principal nem gerenciador ate {@link #definirPrincipal} e {@link #definirGerenciador}. */
    public QuemEPadrao() {
    }

    /** A thread principal do servidor. */
    public void definirPrincipal(Thread t) {
        principal = t;
    }

    /** O objeto cujo monitor e o do gerenciador de plugins ({@code SimplePluginManager}). */
    public void definirGerenciador(Object g) {
        gerenciador = g;
    }

    @Override
    public boolean principal() {
        return Thread.currentThread() == principal;
    }

    @Override
    public boolean threadDeES() {
        return Thread.currentThread().getName().startsWith(PREFIXO_ES);
    }

    @Override
    public boolean seguraGerenciador() {
        Object g = gerenciador;
        return g != null && Thread.holdsLock(g);
    }

    @Override
    public Thread threadPrincipal() {
        return principal;
    }
}
