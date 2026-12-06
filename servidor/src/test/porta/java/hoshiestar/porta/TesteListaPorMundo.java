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

import hoshiestar.regioes.ListaPorMundo;
import hoshiestar.teste.Verifica;

import java.util.Arrays;

/** Degrau C, passo 3: o leitor das listas por mundo (nome ou numero da dimensao, valor opcional). */
public final class TesteListaPorMundo {

    public static void main(String[] args) throws Exception {
        Verifica v = new Verifica("TesteListaPorMundo");
        try {
            ListaPorMundo l = ListaPorMundo.ler("t", "survival:3,smp:2,skyblock:mundo");
            v.igual(3, l.entradas().size(), "tres itens");
            v.sim(!l.entradas().get(0).porNumero && "survival".equals(l.entradas().get(0).nome) && "3".equals(l.entradas().get(0).valor), "nome com valor");
            v.igual("mundo", l.entradas().get(2).valor, "valor 'mundo'");
            ListaPorMundo m = ListaPorMundo.ler("t", " survival , smp,7, -1 ,,  ");
            v.igual(4, m.entradas().size(), "lista sem valores: 4 itens, espacos e itens vazios ignorados");
            v.sim(m.entradas().get(2).porNumero && m.entradas().get(2).dim == 7, "numero e dimensao");
            v.sim(m.entradas().get(3).porNumero && m.entradas().get(3).dim == -1, "numero negativo e dimensao");
            v.sim(m.entradas().get(0).valor == null, "sem ':' o valor e null");
            v.sim(ListaPorMundo.ler("t", null).vazia() && ListaPorMundo.ler("t", "").vazia() && ListaPorMundo.ler("t", " , ").vazia(), "null, vazio e so virgula = lista vazia");
            ListaPorMundo c = ListaPorMundo.ler("t", "SkyBlock:1");
            v.sim(c.achar(9, "skyblock") != null && c.achar(9, "SKYBLOCK") != null, "nome sem diferenca de caixa");
            v.sim(c.achar(9, "outro") == null && c.achar(9, null) == null, "outro nome e nome desconhecido nao casam");
            ListaPorMundo n = ListaPorMundo.ler("t", "nome:1,5:2");
            v.igual("2", n.achar(5, "nome").valor, "numero vence nome para o mesmo mundo");
            ListaPorMundo e = ListaPorMundo.ler("t", ":3,a:1,a:2,5:1,5:9");
            v.igual(3, e.avisos().size(), "avisos: item sem mundo, nome repetido, numero repetido");
            v.igual(2, e.entradas().size(), "repetidos: vale o ultimo (a:2 e 5:9)");
            v.igual("2", e.achar(0, "a").valor, "o ultimo vale (nome)");
            v.igual("9", e.achar(5, null).valor, "o ultimo vale (numero)");
            ListaPorMundo s = ListaPorMundo.ler("t", "a,b,7,8");
            v.igual(Arrays.asList("b", "8"), s.semMundo(new int[] {7, 0}, new String[] {null, "A"}), "semMundo: so o que nao casou");
            ListaPorMundo d = ListaPorMundo.ler("t", "a:b:5");
            v.igual("a:b", d.entradas().get(0).texto, "separa no ULTIMO ':'");
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }
}
