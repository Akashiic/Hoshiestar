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
 * O "bilhete" da porta visto pelo codigo em bytecode 52 (ganchos dos patches). E a copia, sem tipos do pacote 65, do
 * {@code Bilhete} do nucleo ({@code hoshiestar.j21.porta.Bilhete}): quem o cria e a classe 65 que implementa
 * {@link PortaPonte}; o gancho so le {@link #acao}, {@link #releia} e {@link #objeto} e o devolve a
 * {@link PortaPonte#saida} no {@code finally} do involucro, na mesma thread. Nao e compartilhado entre threads.
 */
public final class Ticket {

    /** Rodar o corpo original aqui (carregar). */
    public static final int EXECUTAR = 0;
    /** A principal ja carregou: devolver {@link #objeto}. */
    public static final int ENTREGUE = 1;
    /** Pedido aninhado no corrigir: devolver {@link #objeto} (o chunk em construcao). */
    public static final int DEVOLVER = 2;
    /** Pedido assincrono cancelado antes do comeco: nao carrega, nao roda o Runnable. */
    public static final int CANCELADO = 3;

    /** Onde o corpo comeca (o argumento {@code lugar} de {@link PortaPonte#corpo}). */
    public static final int LUGAR_ETAPA2 = 0;
    public static final int LUGAR_ORIGINAL = 1;
    public static final int LUGAR_CW = 2;

    /** Uma das constantes acima. */
    public int acao = EXECUTAR;
    /** "Releia o mapa antes de carregar" (as voltas; regra I14 do contrato do nucleo). */
    public boolean releia;
    /** O objeto a devolver (ENTREGUE, DEVOLVER) ou null. */
    public Object objeto;
    /** Do nucleo, opacos para o gancho: o mundo, o bilhete do {@code entrada} e o do {@code comecoCorpo}. */
    public Object mundo;
    public Object bilhete;
    public Object bilheteCorpo;

    /** Cria o bilhete; so a classe 65 chama. */
    public Ticket() {
    }
}
