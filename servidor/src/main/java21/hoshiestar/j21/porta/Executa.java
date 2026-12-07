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
 * Por que a carga roda (ou nao) na thread que pediu: a resposta de "quem executa" (docs/13 §3.2, §3.3; pendencia 32:
 * a regra fica num lugar so, {@link Portas#quemExecuta}). Cada valor tem um contador ({@link Contadores#executa}).
 */
public enum Executa {
    /** A thread e a principal. */
    PRINCIPAL,
    /** Excecao (a): thread de E/S de chunks. */
    ES,
    /** Excecao (b): segura o monitor do gerenciador de plugins. */
    GERENCIADOR,
    /** Excecao (c): parada em curso (pedido novo nao espera). */
    PARADA,
    /** Modo contar: thread de fora carrega ela mesma ("seria delegado"). */
    CONTAR,
    /** Antes do fim do primeiro tick nao ha dreno: carrega ela mesma (§3.3). */
    BOOT,
    /** Thread em recuo depois de um prazo vencido (§3.3). */
    RECUO,
    /** Regra A10: segura monitor, carrega ela mesma pela guarda do B. */
    TRAVA,
    /** Entregou ao dreno; a principal executou e o resultado voltou. */
    ENTREGUE,
    /** Entregou, o prazo venceu antes do comeco: desistiu e carregou ela mesma pela guarda do B. */
    VOLTA_PRAZO,
    /** Entregou, a bandeira de parada a acordou antes do comeco: carregou ela mesma pela guarda do B. */
    VOLTA_PARADA,
    /** Entregou, o modo foi rebaixado para contar antes do comeco: carregou ela mesma pela guarda do B. */
    VOLTA_REBAIXOU,
    /** Entregou e o pedido foi cancelado antes do comeco: nao carregou. */
    CANCELADO,
    /** Pedido aninhado (mesma thread ja esta carregando o chunk): nunca espera. */
    ANINHADO,
    /** A mesma thread ja tem o chunk "pedido" (o mesmo pedido continuando, janela da etapa 1). */
    MESMO_PEDIDO,
    /**
     * Pedido contra a propria entrada "sem finally" com a pilha da thread vazia (orfa provavel, §3.4): a entrada e trocada,
     * e a carga roda nesta thread, sem entregar nem esperar, em todo modo. Motivo: pode ser um aninhado verdadeiro (mod que
     * chama {@code originalLoadChunk} direto e cuja geracao pede o mesmo chunk), e o aninhado nunca espera (I5).
     */
    ORFA_PROVAVEL,
    /** Resposta de {@link PortaMundo#comecoCorpo} que nao e aninhado: o corpo segue (nao conta como "quem executa"). */
    CORPO,
    /** Erro do nosso codigo na decisao: segue o caminho de hoje, sem registro (§10). */
    ERRO_NOSSO
}
