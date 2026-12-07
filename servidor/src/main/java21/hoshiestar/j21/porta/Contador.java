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

/** Contadores de um mundo (docs/13 §4 "contadores da porta"; lidos pelo comando e pelos testes). */
public enum Contador {
    /**
     * Chamadas a {@link PortaMundo#entrada}. Inclui a reentrada da principal no dreno (cada pedido entregue e drenado
     * conta 2: o de fora e o da principal carregando em nome dele).
     */
    PEDIDOS,
    /** Pedido aninhado verdadeiro (entrada "carregando" da propria thread, com finally). */
    ANINHADO,
    /** Pedido que parece aninhado contra entrada "sem finally": so conta, em todo modo. */
    ANINHADO_SEM_FINALLY,
    /** Entrada "sem finally" da propria thread trocada por um pedido novo fora de qualquer corpo. */
    ORFA_PROVAVEL,
    /** Entrada da propria thread "com finally" que nao esta na pilha da thread (nao devia acontecer); tratada como orfa. */
    ANOMALIA_PILHA,
    /** A saida do involucro achou a pilha da thread fora de ordem (nao devia acontecer). */
    ANOMALIA_ORDEM,
    /** A mesma thread pediu de novo um chunk que ela ja tem "pedido" (janela da etapa 1). */
    MESMO_PEDIDO,
    /** Pedido de um chunk que outra thread esta carregando (ninguem espera, §3.5). */
    CRUZADO,
    /** Pedidos entregues a fila do dreno. */
    ENTREGUES,
    /** Fatias de espera vencidas (cada uma despeja pilhas). */
    FATIAS_VENCIDAS,
    /** Fatia vencida com a principal presa numa trava da thread que espera. */
    TRAVA_PROVAVEL,
    /** Prazo vencido antes do comeco: a thread desistiu. */
    PRAZO_VENCIDO,
    /** Voltas pela guarda do B antes de carregar ela mesma. */
    VOLTAS_PELA_GUARDA,
    /** Pedidos da fila cancelados antes do comeco. */
    CANCELADOS,
    /** Pedidos acordados pela bandeira de parada. */
    ACORDADOS_PARADA,
    /** Pedidos acordados pelo rebaixamento de modo. */
    ACORDADOS_REBAIXAMENTO,
    /** Pedidos executados pelo dreno. */
    DRENADOS,
    /** Carga drenada que lancou (o erro volta para quem pediu). */
    ERRO_NA_CARGA_DRENADA,
    /** {@link PortaMundo#drenar()} chamado fora da principal (recusado). */
    DRENO_FORA_DA_PRINCIPAL,
    /** {@link ErroAninhado} lancado no pedido aninhado (corrigir). */
    ERRO_ANINHADO_LANCADO,
    /** "Vai publicar" achou a marca de erro aninhado: alguem engoliu o erro; lancado de novo. */
    ERRO_ANINHADO_ENGOLIDO,
    /** Pedido aninhado que recebeu o objeto em construcao (corrigir, opcao (a)). */
    DEVOLVIDO_EM_CONSTRUCAO,
    /** "Vai publicar" com a coordenada ja ocupada por outro objeto. */
    PUBLICACAO_POR_CIMA,
    /** Carga registrada por cima de uma entrada "descarregando". */
    CARGA_DURANTE_DESCARGA,
    /** "Pronto" ou "vai publicar" sem entrada da propria thread. */
    SEM_ENTRADA,
    /** Entradas "sem finally" que sobraram no fim do tick (so conta). */
    SEM_FINALLY_RESTANTES,
    /**
     * Corpo de {@code originalLoadChunk} sem involucro (entrada "sem finally": mod chamando direto) fora da principal: carga
     * fora da principal que a porta nao tem como entregar (R14). Com amostra de pilha {@code FORA_DA_PRINCIPAL}.
     */
    ORIGINAL_DIRETO_FORA_DA_PRINCIPAL,
    /** Erros do nosso codigo (§10). */
    ERRO_NOSSO,
    /** Rebaixamentos de modo feitos. */
    REBAIXAMENTOS
}
