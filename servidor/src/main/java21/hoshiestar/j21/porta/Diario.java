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
 * Saida de log da porta (fatia vencida com pilhas, prazo vencido, trava provavel, erro do nosso codigo, rebaixamento).
 * Chamado de qualquer thread, sem trava da porta segurada. Nao pode chamar a porta. O adaptador real (passo 5) manda ao
 * log do servidor; nos testes, guarda as linhas.
 */
public interface Diario {

    /** Uma linha de aviso (pode ter varias linhas de pilha). {@code erro} pode ser null. */
    void aviso(String texto, Throwable erro);
}
