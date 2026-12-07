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

/**
 * Degrau C, passo 2 (rodada 2): o MARCADOR de dado novo de {@code injetar marcar|ler}. Um bau no ponto fixo do chunk
 * ({@code x = cx*16+8}, {@code y = 250}, {@code z = cz*16+8}) com um papel no slot 0 chamado
 * {@code hoshie-marca-<cx>-<cz>-<valor>}. O nome e unico por chunk e por valor; offline,
 * {@code tools/mundo_entidades.py} o conta como {@code marcador <dim> <nome> <n>} (item com nome em qualquer NBT). Esta classe so
 * guarda a conta do nome e do ponto (nao cita o Minecraft); quem poe o bau e le o item e {@code InjecaoJogo}.
 */
public final class InjecaoMarca {

    /** Altura fixa do bau (longe do terreno; dentro dos 256 blocos). */
    public static final int Y = 250;
    public static final String PREFIXO = "hoshie-marca-";
    /** O valor e minusculo (as opcoes do comando passam por toLowerCase): letras, numeros e '_', ate 24. */
    private static final java.util.regex.Pattern VALOR = java.util.regex.Pattern.compile("[a-z0-9_]{1,24}");

    private InjecaoMarca() {
    }

    public static int x(int cx) {
        return cx * 16 + 8;
    }

    public static int z(int cz) {
        return cz * 16 + 8;
    }

    public static boolean valorValido(String valor) {
        return valor != null && VALOR.matcher(valor).matches();
    }

    /** O nome do item: {@code hoshie-marca-<cx>-<cz>-<valor>} (cx negativo sai com dois tracos: {@code hoshie-marca--7-14-v1}). */
    public static String nome(int cx, int cz, String valor) {
        return PREFIXO + cx + "-" + cz + "-" + valor;
    }

    /** O valor de um nome de marca deste chunk, ou null se o nome nao e de uma marca dele. */
    public static String valorDe(int cx, int cz, String nome) {
        String p = PREFIXO + cx + "-" + cz + "-";
        if (nome == null || !nome.startsWith(p)) {
            return null;
        }
        String v = nome.substring(p.length());
        return valorValido(v) ? v : null;
    }
}
