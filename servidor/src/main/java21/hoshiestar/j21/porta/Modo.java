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

/** Modo da porta por mundo (docs/13 §2.3). A ordem importa: do mais seguro de desfazer ({@link #CONTAR}) ao menos. */
public enum Modo {
    /** Nada muda no jogo: so registra e conta. */
    CONTAR,
    /** Thread que nao e a principal nem excecao entrega a carga ao dreno e espera (§3.3). */
    PRINCIPAL,
    /** PRINCIPAL + o pedido aninhado nao roda a etapa 2 de novo (devolve o objeto ou lanca {@link ErroAninhado}). */
    CORRIGIR;

    /** Em execucao so se vai para modo igual ou mais seguro (corrigir -> principal -> contar). */
    public boolean podeIrPara(Modo novo) {
        return novo.ordinal() <= ordinal();
    }

    /** Le "contar", "principal" ou "corrigir" (como no hoshiestar.yml). Devolve null se o texto nao e um modo. */
    public static Modo de(String texto) {
        if (texto == null) {
            return null;
        }
        switch (texto.trim()) {
            case "contar":
                return CONTAR;
            case "principal":
                return PRINCIPAL;
            case "corrigir":
                return CORRIGIR;
            default:
                return null;
        }
    }
}
