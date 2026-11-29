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
package hoshiestar.paralelo;

/**
 * Pedidos de injecao de falha para os testes do plano (secao 10: {@code hoshie paralelo injetar ...}), so com
 * {@code -Dhoshiestar.paralelo.teste=true} ({@link Congelar#TESTE}). Passo 4: so {@code quebrar} (em serie, quebra um
 * tile ja despachado para um lote; o tile tem de ser pulado pela reconferencia e a conservacao tem de fechar). Passo 6:
 * {@code erro} (um tile de lote lanca numa thread de regiao), {@code erro_serie} (o laco em serie lanca com lotes ja
 * montados), {@code escrever} e {@code carregar} (um tile de lote faz uma operacao proibida: vira pedido delegado) e
 * {@code dormir} (um tile de lote dorme: a barreira despeja as pilhas a cada fatia). Revisao do passo 6 (I2):
 * {@code prender} (um tile de lote faz um pedido delegado cuja operacao fica presa na thread do servidor, como uma carga
 * de chunk que nao volta). Quem executa e o adaptador.
 *
 * <p>O comando (qualquer thread) so anota o pedido; a thread do servidor o tira e executa no proximo tick com lotes. Sem
 * Minecraft.
 */
public final class Injecao {

    /** Pedido de quebrar: {x, y, z} ou vazio (o servidor escolhe: o primeiro bau com itens dos lotes). null = nenhum. */
    private static volatile int[] quebrar;
    /** O que aconteceu com o ultimo pedido (texto para o log e o estado). */
    static volatile String ultimo = "nenhum pedido";

    private Injecao() {
    }

    /** Anota o pedido. Devolve a resposta do comando. */
    public static String pedirQuebrar(int[] xyz) {
        if (!Congelar.TESTE) {
            return "injetar so existe com -Dhoshiestar.paralelo.teste=true";
        }
        quebrar = xyz == null ? new int[0] : xyz.clone();
        return "injetar quebrar: pedido anotado" + (xyz == null ? " (o primeiro bau com itens dos lotes)" : " em (" + xyz[0] + ", " + xyz[1] + ", " + xyz[2] + ")")
                + "; o servidor quebra em serie, depois do despacho, no proximo tick com lotes (modo sombra_ordenada). Resultado no log e no 'estado'.";
    }

    /** Thread do servidor: tira o pedido (ou null). */
    static synchronized int[] tirarQuebrar() {
        int[] q = quebrar;
        quebrar = null;
        return q;
    }

    /** Thread do servidor: devolve o pedido (nao havia tile para quebrar neste tick), se nenhum outro chegou. */
    static synchronized void devolver(int[] q) {
        if (quebrar == null) {
            quebrar = q;
        }
    }

    public static String ultimo() {
        return ultimo;
    }

    // ---- passo 6: erro, erro_serie, escrever, carregar, dormir (so com -Dhoshiestar.paralelo.teste=true)

    /** Os pedidos do passo 6. Cada um e tirado uma vez, por quem o executa. */
    public static final int ERRO = 0, ERRO_SERIE = 1, ESCREVER = 2, CARREGAR = 3, DORMIR = 4, PRENDER = 5;
    static final String[] NOMES = {"erro", "erro_serie", "escrever", "carregar", "dormir", "prender"};
    private static final java.util.concurrent.atomic.AtomicLongArray PEDIDOS = new java.util.concurrent.atomic.AtomicLongArray(NOMES.length);

    /** O codigo do pedido pelo nome do comando, ou -1. */
    public static int codigo(String nome) {
        for (int i = 0; i < NOMES.length; i++) {
            if (NOMES[i].equalsIgnoreCase(nome)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Anota um pedido do passo 6. {@code valor}: os milissegundos de {@code dormir} e de {@code prender}; para os outros,
     * qualquer valor positivo. Devolve a resposta do comando.
     */
    public static String pedir(int qual, long valor) {
        if (!Congelar.TESTE) {
            return "injetar so existe com -Dhoshiestar.paralelo.teste=true";
        }
        if (qual < 0 || qual >= NOMES.length) {
            return "injetar: pedido desconhecido";
        }
        PEDIDOS.set(qual, valor <= 0L ? 1L : valor);
        switch (qual) {
            case ERRO:
                return "injetar erro: anotado; o primeiro tile de lote que uma thread de regiao ticar lanca uma excecao (modo paralelo)";
            case ERRO_SERIE:
                return "injetar erro_serie: anotado; no proximo tick com lotes ja montados, o laco em serie lanca uma excecao antes da fase";
            case ESCREVER:
                return "injetar escrever: anotado; o primeiro tile de lote que uma thread de regiao ticar escreve um bloco em outra regiao";
            case CARREGAR:
                return "injetar carregar: anotado; o primeiro tile de lote que uma thread de regiao ticar pede a carga de um chunk fora da regiao";
            case PRENDER:
                return "injetar prender: anotado; o primeiro tile de lote que uma thread de regiao ticar faz um pedido delegado cuja operacao fica presa "
                        + PEDIDOS.get(PRENDER) + " ms na thread do servidor";
            default:
                return "injetar dormir: anotado; o primeiro tile de lote que uma thread de regiao ticar dorme " + PEDIDOS.get(DORMIR) + " ms";
        }
    }

    /** Tira o pedido (0 = nao havia). Qualquer thread; so um o recebe. */
    static long tirar(int qual) {
        return Congelar.TESTE ? PEDIDOS.getAndSet(qual, 0L) : 0L;
    }

    /** Ha pedido anotado (sem tirar)? */
    static boolean pendente(int qual) {
        return Congelar.TESTE && PEDIDOS.get(qual) != 0L;
    }

    /** Ha algum pedido dos que rodam dentro de um tile de lote (erro, escrever, carregar, dormir, prender)? Um campo lido por tile. */
    static boolean algumNoLote() {
        return Congelar.TESTE && (PEDIDOS.get(ERRO) | PEDIDOS.get(ESCREVER) | PEDIDOS.get(CARREGAR) | PEDIDOS.get(DORMIR) | PEDIDOS.get(PRENDER)) != 0L;
    }
}
