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

import org.bukkit.event.Event;

/**
 * As guardas que nao precisam de classe do Minecraft (plano do Degrau B, secao 4): evento do Forge
 * ({@code EventBus.post}), evento do Bukkit ({@code SimplePluginManager.callEvent}), pacote ({@code sendPacket}) e
 * sorteio no {@code world.rand} ({@code ThermiteRandom.next}). Ficam fora de {@code GanchosParalelo} de proposito: o
 * {@code EventBus} e o {@code ThermiteRandom} sao usados cedo, e carregar uma classe que cita {@code World} nessa hora
 * poderia carregar o {@code World} antes dos mixins.
 *
 * <p>Modo "contar" (passo 3): nada muda o retorno nem barra. Fase FECHADA = um teste de campo e volta. Passo 4: o
 * {@code callEvent} sem ouvinte, com um lote do modo {@code sombra_ordenada} aberto, volta sem entrar no
 * {@code synchronized} ({@link #eventoBukkit}).
 */
public final class GanchosEventos {

    private GanchosEventos() {
    }

    private static int quem() {
        return Thread.currentThread() == Guardas.servidor ? Guardas.SERVIDOR : Guardas.ESTRANHA;
    }

    /**
     * Topo de {@code EventBus.post}. Devolve verdadeiro so no modo paralelo, com a fase rodando, numa thread de regiao com
     * lote aberto: o patch volta com {@link #postDelegado} (o {@code post} roda na thread do servidor; nenhum ouvinte do
     * Forge roda em thread de regiao). Fora disso so conta e devolve falso.
     */
    public static boolean eventoForge() {
        if (Congelar.TESTE) {
            Diagnostico.visto(Guardas.Op.EVENTO_FORGE);
        }
        int f = Guardas.fase;
        if (f == Guardas.FECHADA) {
            return false;
        }
        if (f == Guardas.RODANDO) {
            FaseParalela fp = FaseParalela.atual;
            return fp != null && fp.guarda(Guardas.Op.EVENTO_FORGE, null, false, 0, 0, false) == FaseParalela.DELEGA;
        }
        int quem = quem();
        Guardas.Res r = Guardas.decidir(Guardas.Op.EVENTO_FORGE, f, quem,
                quem == Guardas.SERVIDOR ? Guardas.regiaoAberta : -1, -2, false, false);
        Registro.registrar(Guardas.Op.EVENTO_FORGE, r, 0, 0, -1);
        return false;
    }

    static final class OpPost implements Operacao<Boolean> {
        final cpw.mods.fml.common.eventhandler.EventBus bus;
        final cpw.mods.fml.common.eventhandler.Event evento;

        OpPost(cpw.mods.fml.common.eventhandler.EventBus bus, cpw.mods.fml.common.eventhandler.Event evento) {
            this.bus = bus;
            this.evento = evento;
        }

        @Override
        public Boolean rodar() {
            return bus.post(evento) ? Boolean.TRUE : Boolean.FALSE;
        }
    }

    /** Segunda chamada do patch do {@code EventBus.post}: o pedido delegado. */
    public static boolean postDelegado(cpw.mods.fml.common.eventhandler.EventBus bus, cpw.mods.fml.common.eventhandler.Event evento) {
        FaseParalela fp = FaseParalela.atual;
        OpPost op = new OpPost(bus, evento);
        if (fp == null) {
            return op.rodar().booleanValue(); // nunca deveria: a guarda so manda delegar com a fase instalada
        }
        return fp.delegar(Guardas.Op.EVENTO_FORGE, null, false, 0, 0, op).booleanValue();
    }

    static final class OpCallEvent implements Operacao<Void> {
        final org.bukkit.plugin.PluginManager pm;
        final Event evento;

        OpCallEvent(org.bukkit.plugin.PluginManager pm, Event evento) {
            this.pm = pm;
            this.evento = evento;
        }

        @Override
        public Void rodar() {
            pm.callEvent(evento);
            return null;
        }
    }

    static final class OpSorteio implements Operacao<Integer> {
        final thermos.thermite.ThermiteRandom rand;
        final int bits;

        OpSorteio(thermos.thermite.ThermiteRandom rand, int bits) {
            this.rand = rand;
            this.bits = bits;
        }

        @Override
        public Integer rodar() {
            return Integer.valueOf(rand.next(bits));
        }
    }

    /** Segunda chamada do patch do {@code ThermiteRandom.next}: o sorteio no {@code rand} do mundo roda na thread do servidor. */
    public static int sorteioDelegado(thermos.thermite.ThermiteRandom rand, int bits) {
        FaseParalela fp = FaseParalela.atual;
        OpSorteio op = new OpSorteio(rand, bits);
        if (fp == null) {
            return op.rodar().intValue(); // nunca deveria: a guarda so manda delegar com a fase instalada
        }
        return fp.delegar(Guardas.Op.SORTEIO, null, false, 0, 0, op).intValue();
    }

    /** Carrega as classes das operacoes na thread do servidor, antes da primeira fase paralela. */
    static void precarregar() throws ClassNotFoundException {
        Class.forName(OpPost.class.getName());
        Class.forName(OpCallEvent.class.getName());
        Class.forName(OpSorteio.class.getName());
    }

    /**
     * Topo de {@code SimplePluginManager.callEvent} (antes de qualquer synchronized). Devolve verdadeiro so com um lote do
     * modo {@code sombra_ordenada} aberto pela thread do servidor, evento sincrono e nenhum ouvinte: o patch volta sem
     * entrar no {@code synchronized} (plano, secao 4: efeito igual, o {@code fireEvent} nao teria ninguem a chamar). Em
     * {@code sombra} sempre falso.
     */
    public static boolean eventoBukkit(org.bukkit.plugin.PluginManager pm, Event e) {
        if (Congelar.TESTE) {
            Diagnostico.visto(Guardas.Op.EVENTO_BUKKIT);
        }
        int f = Guardas.fase;
        if (f == Guardas.FECHADA) {
            return false;
        }
        if (f == Guardas.RODANDO) {
            return eventoBukkitNaFase(pm, e);
        }
        int quem = quem();
        int ctx = quem == Guardas.SERVIDOR ? Guardas.regiaoAberta : -1;
        if (quem == Guardas.SERVIDOR && ctx < 0) {
            return false; // fora de tile de regiao elegivel: evento de tile em serie, nada a conferir
        }
        boolean ouvinte = true; // na duvida, conta como "tem ouvinte" (nunca a favor de liberar)
        try {
            ouvinte = e == null || e.getHandlers().getRegisteredListeners().length > 0;
        } catch (Throwable t) {
            // fica true
        }
        Guardas.Res r = Guardas.decidir(Guardas.Op.EVENTO_BUKKIT, Guardas.fase, quem, ctx, -2, false, ouvinte);
        Registro.registrar(Guardas.Op.EVENTO_BUKKIT, r, 0, 0, -1);
        if (!Guardas.loteAberto || quem != Guardas.SERVIDOR || ouvinte) {
            return false;
        }
        try {
            return !e.isAsynchronous();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Passo 6: {@code callEvent} com a fase rodando. Thread de regiao com lote aberto: evento sincrono sem ouvinte volta sem
     * entrar no {@code synchronized} (como no passo 4); com ouvinte, assincrono, ou com a lista ilegivel, o
     * {@code callEvent} original roda na thread do servidor (pedido delegado): NENHUM ouvinte de plugin roda em thread de
     * regiao (decisao 38f). Um evento assincrono chamado ali da o mesmo erro que o tile receberia em serie (o original
     * recusa evento assincrono vindo da thread principal). Qualquer outra thread: o original, sem mudanca.
     */
    private static boolean eventoBukkitNaFase(org.bukkit.plugin.PluginManager pm, Event e) {
        FaseParalela fp = FaseParalela.atual;
        if (fp == null || fp.loteDaThread() == null) {
            return false; // thread do servidor atendendo um pedido, ou thread estranha: evento nao passa pelo portao
        }
        boolean ouvinte = true; // sem conseguir ler a lista: "tem ouvinte" (nunca a favor de pular o evento)
        boolean sincrono = false;
        try {
            ouvinte = e == null || e.getHandlers().getRegisteredListeners().length > 0;
            sincrono = e != null && !e.isAsynchronous();
        } catch (Throwable t) {
            ouvinte = true;
        }
        if (!ouvinte && sincrono) {
            Guardas.contar(Guardas.Op.EVENTO_BUKKIT, Guardas.Res.SEGUE);
            return true; // ninguem a chamar: o fireEvent nao faria nada
        }
        if (pm != fp.monitor()) {
            fp.sinal("callEvent num gerenciador de plugins que nao e o do monitor declarado");
        }
        fp.delegar(Guardas.Op.EVENTO_BUKKIT, null, false, 0, 0, new OpCallEvent(pm, e));
        return true;
    }

    /**
     * Topo de {@code NetHandlerPlayServer.sendPacket}. Verdadeiro so no modo paralelo, numa thread de regiao com lote
     * aberto: o patch delega ({@code Delegados.sendPacket}).
     */
    public static boolean pacote() {
        if (Congelar.TESTE) {
            Diagnostico.visto(Guardas.Op.PACOTE);
        }
        int f = Guardas.fase;
        if (f == Guardas.FECHADA) {
            return false;
        }
        if (f == Guardas.RODANDO) {
            FaseParalela fp = FaseParalela.atual;
            return fp != null && fp.guarda(Guardas.Op.PACOTE, null, false, 0, 0, false) == FaseParalela.DELEGA;
        }
        int quem = quem();
        if (quem != Guardas.SERVIDOR || Guardas.regiaoAberta < 0) {
            return false; // rede de outra thread ou de tile em serie: fora da conta
        }
        Guardas.Res r = Guardas.decidir(Guardas.Op.PACOTE, f, quem, Guardas.regiaoAberta, -2, false, false);
        Registro.registrar(Guardas.Op.PACOTE, r, 0, 0, -1);
        return false;
    }

    /**
     * Topo de {@code ThermiteRandom.next}: so o {@code rand} do mundo da fase, sorteado dentro de tile de regiao elegivel.
     * Verdadeiro so no modo paralelo, numa thread de regiao com lote aberto: o patch volta com {@link #sorteioDelegado}.
     */
    public static boolean sorteio(Object rand) {
        int f = Guardas.fase;
        if (f == Guardas.FECHADA || rand != Guardas.randDoMundo) {
            return false;
        }
        if (f == Guardas.RODANDO) {
            FaseParalela fp = FaseParalela.atual;
            return fp != null && fp.guarda(Guardas.Op.SORTEIO, null, false, 0, 0, false) == FaseParalela.DELEGA;
        }
        int quem = quem();
        if (quem != Guardas.SERVIDOR || Guardas.regiaoAberta < 0) {
            return false;
        }
        Guardas.Res r = Guardas.decidir(Guardas.Op.SORTEIO, f, quem, Guardas.regiaoAberta, -2, false, false);
        Registro.registrar(Guardas.Op.SORTEIO, r, 0, 0, -1);
        return false;
    }
}
