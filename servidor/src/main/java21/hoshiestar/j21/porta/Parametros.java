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
 * Parametros de um mundo, ja lidos e validados do hoshiestar.yml pelo codigo em volta (passo 3, {@code ParametrosPorta};
 * a ligacao e do passo 5). Imutavel; fixo por mundo ate o proximo boot.
 *
 * @param avisoEsperaMs        {@code porta.aviso_espera_ms}: fatia da espera da thread de fora (so avisa e despeja pilhas)
 * @param prazoMs              {@code porta.prazo_ms}: pedido ainda na fila depois disso -> a thread desiste e carrega ela
 *                             mesma, pela guarda do B (so ANTES de a principal comecar)
 * @param recuoMs              {@code porta.recuo_s} x 1000: depois de um prazo vencido, os pedidos da thread nao esperam
 * @param travaNaoEntrega      {@code porta.trava_nao_entrega} (A10): thread que segura monitor carrega ela mesma
 * @param aninhadoGeracaoErro  {@code porta.aninhado_geracao: erro} (true) ou {@code contar} (false); so no corrigir
 * @param aninhadoEtapa2Devolver {@code porta.aninhado_etapa2: devolver} (true) ou {@code erro} (false); so no corrigir
 */
public record Parametros(long avisoEsperaMs, long prazoMs, long recuoMs, boolean travaNaoEntrega,
                         boolean aninhadoGeracaoErro, boolean aninhadoEtapa2Devolver) {

    /** Valida: fatia e prazo maiores que zero; recuo maior ou igual a zero. */
    public Parametros {
        if (avisoEsperaMs <= 0 || prazoMs <= 0 || recuoMs < 0) {
            throw new IllegalArgumentException("parametros da porta invalidos: aviso_espera_ms=" + avisoEsperaMs
                    + " prazo_ms=" + prazoMs + " recuo_ms=" + recuoMs);
        }
    }

    /** Os padroes da §11 do docs/13 (1000 ms, 5000 ms, 60 s, A10 desligada, erro, devolver). */
    public static Parametros padrao() {
        return new Parametros(1000, 5000, 60_000, false, true, true);
    }
}
