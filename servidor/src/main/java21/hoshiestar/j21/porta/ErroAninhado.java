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
 * Erro da opcao (b) do pedido aninhado (docs/13 §3.4): estende {@link Error}, nao {@code Exception}, porque o
 * {@code catch (Exception)} de EntityList e TileEntity anularia a entidade ou o tile em silencio. Quando a porta o lanca,
 * marca a entrada do chunk; {@link PortaMundo#vaiPublicar} lanca de novo se a carga chegou ate la com a marca (alguem
 * engoliu o primeiro).
 */
public final class ErroAninhado extends Error {

    private static final long serialVersionUID = 1L;

    /** Coordenada do chunk do pedido aninhado. */
    public final int x;
    /** Coordenada do chunk do pedido aninhado. */
    public final int z;

    /** Erro do pedido aninhado de (x, z); {@code onde} vai na mensagem. */
    public ErroAninhado(int x, int z, String onde) {
        super("Hoshiestar porta: pedido aninhado do chunk (" + x + ", " + z + ") " + onde
                + " (a thread pediu o chunk que ela mesma esta carregando)");
        this.x = x;
        this.z = z;
    }
}
