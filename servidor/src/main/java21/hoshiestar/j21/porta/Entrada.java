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
 * Uma entrada do registro por chunk (docs/13 §4): existe so enquanto o chunk esta em transito.
 * <p>
 * Invariante de escrita: so a thread {@link #dono} escreve {@code estado}, {@code objeto}, {@code objetoPermiteErro} e
 * {@code erroAninhado} (todos volateis, lidos por qualquer thread). A entrada sai do registro so por remocao condicional
 * ({@code reg.remove(chave, esta)}), nunca por chave sozinha.
 */
public final class Entrada {

    /** Chave do chunk ({@link PortaMundo#chave}). */
    public final long chave;
    /** Coordenada do chunk. */
    public final int x;
    /** Coordenada do chunk. */
    public final int z;
    /** A thread que executa a carga (dono da carga). */
    public final Thread dono;
    /** Nasceu num involucro de forma livre, com try/finally que a tira (false = "sem finally": originalLoadChunk direto). */
    public final boolean comFinally;
    /** Nome da thread que pediu (no dreno, a thread de fora; senao, o dono). Para o {@code hoshie porta quem}. */
    public final String pedidoPor;
    /**
     * Marca de pedido aninhado que segue como hoje (contar/principal, ou contra "sem finally"): NUNCA vai ao registro, so
     * a pilha da thread, para o comeco do corpo desse mesmo pedido nao o contar de novo.
     */
    final boolean marcaAninhado;
    /**
     * Marca de pedido cruzado (a carga de outra thread esta em transito): NUNCA vai ao registro, so a pilha da thread, para
     * o comeco do corpo desse mesmo pedido nao contar o cruzado de novo. Tipo separado da marca de aninhado: nunca casa com
     * {@link PilhaThread#temMarcaAninhado} (senao um aninhado verdadeiro no corrigir passaria sem a acao).
     */
    final boolean marcaCruzado;
    /** O mundo da marca (a pilha da thread e de todos os mundos); null nas entradas comuns. */
    final PortaMundo mundoDaMarca;
    /**
     * So na marca de cruzado: a entrada que o corpo ORIGINAL deste mesmo pedido criou debaixo dela (a outra carga acabou
     * antes do corpo). A saida da marca a tira. So a propria thread le e escreve (a marca nunca vai ao registro).
     */
    Entrada doCorpo;

    volatile Estado estado;
    volatile Object objeto;
    volatile boolean objetoPermiteErro;
    volatile boolean erroAninhado;

    Entrada(long chave, int x, int z, Thread dono, boolean comFinally, String pedidoPor, Estado estado) {
        this(chave, x, z, dono, comFinally, pedidoPor, estado, null, false);
    }

    /**
     * {@code mundoDaMarca} != null: marca (so na pilha da thread, nunca no registro); de cruzado se {@code cruzado}, senao
     * de aninhado.
     */
    Entrada(long chave, int x, int z, Thread dono, boolean comFinally, String pedidoPor, Estado estado, PortaMundo mundoDaMarca,
            boolean cruzado) {
        this.marcaAninhado = mundoDaMarca != null && !cruzado;
        this.marcaCruzado = mundoDaMarca != null && cruzado;
        this.mundoDaMarca = mundoDaMarca;
        this.chave = chave;
        this.x = x;
        this.z = z;
        this.dono = dono;
        this.comFinally = comFinally;
        this.pedidoPor = pedidoPor;
        this.estado = estado;
    }

    /** Estado atual. */
    public Estado estado() {
        return estado;
    }

    /** O objeto em construcao (etapa 2 ou o montado pelo ACL), ou null. */
    public Object objeto() {
        return objeto;
    }

    /** Marca "erro aninhado": a porta lancou {@link ErroAninhado} para este chunk. */
    public boolean erroAninhado() {
        return erroAninhado;
    }

    /** E uma marca (de aninhado ou de cruzado): so na pilha da thread, nunca no registro. */
    boolean marca() {
        return mundoDaMarca != null;
    }

    @Override
    public String toString() {
        return "(" + x + ", " + z + ") " + estado + " dono=" + dono.getName() + (comFinally ? "" : " sem-finally")
                + (erroAninhado ? " erro-aninhado" : "") + " pedido-por=" + pedidoPor;
    }
}
