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
 * Ponto de observacao para os testes (bateria e mutacoes): chamado em pontos fixos da porta, sem trava da porta
 * segurada, na thread que passa por ali. Serve para atrasar uma thread (provocar a corrida) ou contar. Padrao: nenhum
 * ({@link Portas#definirGancho}); custa uma leitura volatil por ponto. So o ponto {@link Ponto#DECIDIR} pode lancar
 * (simula erro do nosso codigo: vira {@link Contador#ERRO_NOSSO}); nos outros, o que lancar sobe para quem chamou a porta.
 */
public interface GanchoTeste {

    /** Os pontos. */
    enum Ponto {
        /** Comeco da decisao de {@link PortaMundo#entrada} (dentro da protecao de erro do nosso codigo). */
        DECIDIR,
        /** A thread de fora acabou de por o pedido na fila (antes de reler a bandeira e o modo). */
        ENFILEIROU,
        /** A thread de fora vai tentar desistir (prazo vencido), antes da troca atomica. */
        VAI_DESISTIR,
        /** A thread de fora ganhou a troca NA_FILA -> DESISTIU_PRAZO, antes de tirar o pedido da fila. */
        DESISTIU,
        /** A principal ganhou a troca NA_FILA -> EM_EXECUCAO, antes de chamar o jogo. */
        PEGOU,
        /** A principal terminou o pedido (antes de acordar quem espera). */
        CONCLUIU,
        /** A thread vai passar de novo pela guarda do B para carregar ela mesma. */
        VAI_VOLTAR,
        /**
         * A parada ou o rebaixamento acabou de varrer a fila de um mundo ({@code x = z = 0}), antes de seguir. Serve para provar
         * a ordem "escreve o campo volatil, depois varre": um pedido que entra aqui tem de ver a bandeira ou o modo novo.
         */
        VARREU_FILA
    }

    /** Chamado no ponto, com o mundo e a coordenada. */
    void em(Ponto ponto, PortaMundo mundo, int x, int z);
}
