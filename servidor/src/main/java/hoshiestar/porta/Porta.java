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
 * Estado da porta de carga de chunk (Degrau C): as chaves gerais ({@code static final}, lidas uma vez do hoshiestar.yml), as
 * chaves lidas e as recusas do boot. Os ganchos (passo 5) ficam em {@link GanchosPorta}. Desligado (padrao) = comportamento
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

    /** O registro do boot ja rodou ({@link #configurar})? Antes dele a porta NAO liga (pendencia 36b: falha fechada). */
    private static volatile boolean registrado;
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
        registrado = true; // por ultimo: quem le naoLiga() depois ve recusas e params ja escritos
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

    /**
     * A porta esta ligada no config mas NAO liga? Entao nenhum gancho dela roda. Dois casos: o pacote Java 21 esta
     * indisponivel ({@code Recusas.motivoNaoLiga}), ou o registro do boot ({@link RegistroPorta#registrar}) ainda nao rodou
     * (pendencia 36b do passo 4: antes do registro a resposta era "liga", falha aberta; agora e "nao liga" ate o registro
     * avaliar). Todo gancho checa isto, nao so {@link #LIGADO}.
     */
    public static boolean naoLiga() {
        return LIGADO && (!registrado || recusas.motivoNaoLiga != null);
    }

    /** Por que nao liga (null se liga ou se a porta esta desligada no config). */
    public static String motivoNaoLiga() {
        if (!LIGADO) {
            return null;
        }
        return !registrado ? "o registro do boot da porta ainda nao rodou" : recusas.motivoNaoLiga;
    }

    public static String linhaDeEstado() {
        ParametrosPorta p = params;
        if (p == null) {
            return "chaves ainda nao lidas";
        }
        List<String> forte = recusas.motivosModoForte;
        return "porta " + (LIGADO ? "ligada" : "desligada") + ", modo padrao " + p.modo + "; leitura "
                + (LEITURA_LIGADA ? "ligada" : "desligada") + "; gravacao " + (GRAVACAO_LIGADA ? "ligada" : "desligada")
                + "; ganchos do passo 5 (so o modo contar roda: registram e contam, nada muda no jogo)"
                + (forte.isEmpty() ? "" : "; modo forte recusado: " + forte.size() + " motivo(s)")
                + (naoLiga() ? "; porta recusa ligar: " + motivoNaoLiga() : ""); // Java 21 (passo 4)
    }
}
