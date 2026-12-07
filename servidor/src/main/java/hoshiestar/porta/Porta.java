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

import hoshiestar.config.HoshiestarConfig;

import java.util.Collections;
import java.util.List;

/**
 * Estado da porta de carga de chunk (Degrau C). No passo 3 so ha as chaves gerais ({@code static final}, lidas uma vez do
 * hoshiestar.yml), as chaves lidas e as recusas do boot; nenhum gancho existe ainda. Desligado (padrao) = comportamento
 * original. Nao cita o Minecraft nem o Bukkit.
 */
public final class Porta {

    public static final String ID = "porta";

    /** {@code porta.ligado}, lido uma vez. false = nenhum gancho da porta roda (os ganchos vem nos passos seguintes). */
    public static final boolean LIGADO = lerLigado(0);
    /** {@code leitura.ligado}, lido uma vez. false = nenhum gancho da politica de leitura roda. */
    public static final boolean LEITURA_LIGADA = lerLigado(1);
    /** {@code gravacao.ligado}, lido uma vez. false = nenhum gancho do conserto de gravacao roda. */
    public static final boolean GRAVACAO_LIGADA = lerLigado(2);

    private static volatile ParametrosPorta params;
    private static volatile Recusas.Resultado recusas = new Recusas.Resultado(
            Collections.singletonList("recusas do boot nao avaliadas: o registro da porta nao rodou"), Collections.<String>emptyList());

    private Porta() {
    }

    private static boolean lerLigado(int qual) {
        try {
            HoshiestarConfig c = HoshiestarConfig.atual();
            return qual == 0 ? c.porta_ligado : qual == 1 ? c.leitura_ligado : c.gravacao_ligado;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Chamado uma vez pelo registro do boot. */
    public static void configurar(ParametrosPorta p, Recusas.Resultado r) {
        recusas = r;
        params = p;
    }

    /** As chaves lidas, ou null se o registro nao rodou. */
    public static ParametrosPorta parametros() {
        return params;
    }

    public static Recusas.Resultado recusas() {
        return recusas;
    }

    /** Ha modo forte pedido e recusado (ligado no config, mas os mundos ficam em contar)? */
    public static boolean recusado() {
        ParametrosPorta p = params;
        return LIGADO && p != null && ((p.pedeModoForte() && recusas.modoForteRecusado()) || recusas.motivoNaoLiga != null);
    }

    /** A porta esta ligada no config mas recusa ligar (pacote Java 21 indisponivel)? Entao nenhum gancho dela roda. */
    public static boolean naoLiga() {
        return LIGADO && recusas.motivoNaoLiga != null;
    }

    public static String linhaDeEstado() {
        ParametrosPorta p = params;
        if (p == null) {
            return "chaves ainda nao lidas";
        }
        List<String> forte = recusas.motivosModoForte;
        return "porta " + (LIGADO ? "ligada" : "desligada") + ", modo padrao " + p.modo + "; leitura "
                + (LEITURA_LIGADA ? "ligada" : "desligada") + "; gravacao " + (GRAVACAO_LIGADA ? "ligada" : "desligada")
                + "; nenhum gancho ainda (passo 3)" + (forte.isEmpty() ? "" : "; modo forte recusado: " + forte.size() + " motivo(s)")
                + (naoLiga() ? "; porta recusa ligar: " + recusas.motivoNaoLiga : ""); // Java 21 (passo 4)
    }
}
