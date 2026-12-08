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
 * Marca o erro do JOGO (a carga drenada que lancou na principal) quando o nucleo o relanca na thread que pediu: o gancho
 * distingue "erro nosso" (engolido e contado) de "erro do jogo" (tem de chegar a quem pediu, como hoje) e relanca a
 * {@link #causa}. Sem pilha propria (so carrega a causa).
 */
public final class ErroDoJogo extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** O erro original, lancado pelo jogo. */
    public final Throwable causa;

    public ErroDoJogo(Throwable causa) {
        super(String.valueOf(causa), causa, false, false);
        this.causa = causa;
    }
}
