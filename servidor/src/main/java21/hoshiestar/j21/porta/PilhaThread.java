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
 * Estado por thread (um {@code ThreadLocal} de {@link Portas}): so a propria thread le e escreve; sem trava.
 * <ul>
 * <li>A pilha das entradas "com finally" que esta thread segura agora (todos os mundos). Empilha so quando um involucro
 * (ou callStage2 vindo do tick) registra a entrada, desempilha so no {@code finally} dele ({@link PortaMundo#saida}).
 * "Fora de qualquer corpo" = pilha vazia.</li>
 * <li>O fim do recuo (§3.3), em nanos do {@link Relogio}.</li>
 * <li>O pedido que a principal esta executando no dreno (para gravar "pedido por" na entrada).</li>
 * </ul>
 */
final class PilhaThread {

    private Entrada[] itens = new Entrada[8];
    private int n;
    boolean emRecuo;
    long recuoAte;
    Pedido emNomeDe;

    void empilhar(Entrada e) {
        if (n == itens.length) {
            Entrada[] maior = new Entrada[n * 2];
            System.arraycopy(itens, 0, maior, 0, n);
            itens = maior;
        }
        itens[n++] = e;
    }

    /** Tira {@code e}. True se estava no topo (ordem certa); false se estava mais abaixo ou nao estava. */
    boolean desempilhar(Entrada e) {
        if (n > 0 && itens[n - 1] == e) {
            itens[--n] = null;
            return true;
        }
        for (int i = n - 2; i >= 0; i--) {
            if (itens[i] == e) {
                System.arraycopy(itens, i + 1, itens, i, n - i - 1);
                itens[--n] = null;
                return false;
            }
        }
        return false;
    }

    boolean contem(Entrada e) {
        for (int i = n - 1; i >= 0; i--) {
            if (itens[i] == e) {
                return true;
            }
        }
        return false;
    }

    /** Ha na pilha uma marca de aninhado da mesma chave (o pedido aninhado que segue como hoje esta em curso)? */
    boolean temMarcaAninhado(PortaMundo mundo, long chave) {
        for (int i = n - 1; i >= 0; i--) {
            if (itens[i].marcaAninhado && itens[i].chave == chave && itens[i].mundoDaMarca == mundo) {
                return true;
            }
        }
        return false;
    }

    /** Ha na pilha uma marca de cruzado da mesma chave (o pedido cruzado, ja contado na entrada, esta em curso)? */
    boolean temMarcaCruzado(PortaMundo mundo, long chave) {
        return marcaCruzado(mundo, chave) != null;
    }

    /** A marca de cruzado da mesma chave mais acima na pilha, ou null. */
    Entrada marcaCruzado(PortaMundo mundo, long chave) {
        for (int i = n - 1; i >= 0; i--) {
            if (itens[i].marcaCruzado && itens[i].chave == chave && itens[i].mundoDaMarca == mundo) {
                return itens[i];
            }
        }
        return null;
    }

    /** "Fora de qualquer corpo": nenhuma entrada de carga (as marcas, de aninhado ou de cruzado, nao contam). */
    boolean semCarga() {
        for (int i = n - 1; i >= 0; i--) {
            if (!itens[i].marca()) {
                return false;
            }
        }
        return true;
    }

    boolean vazia() {
        return n == 0;
    }

    int tamanho() {
        return n;
    }
}
