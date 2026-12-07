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
package hoshiestar.ponte21;

/**
 * Fachada em bytecode 52 (Degrau C, passo 4): a interface que as classes do pacote {@code hoshiestar.j21} (bytecode 65)
 * implementam para a fachada achar e chamar por reflexao. So usa tipos do JDK: nao cita o Minecraft nem classe 65
 * (o javac 8 recusa citar classe 65).
 */
public interface Sonda21 {
    /** Executa a sonda; devolve valores para quem chamou conferir. */
    Object[] executar(Object argumento);
}
