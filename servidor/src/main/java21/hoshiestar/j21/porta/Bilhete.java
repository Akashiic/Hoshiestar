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
 * Resposta de {@link PortaMundo#entrada} e de {@link PortaMundo#comecoCorpo}: o que o gancho faz agora. Imutavel.
 * Todo bilhete devolvido por {@code entrada} (e o de {@code comecoCorpo} com {@link #temEntrada()}) tem de ir a
 * {@link PortaMundo#saida} no {@code finally} do involucro, na mesma thread.
 */
public final class Bilhete {

    /** O que fazer. */
    public enum Acao {
        /** Rodar o corpo original aqui (carregar). */
        EXECUTAR,
        /** A principal ja carregou: devolver {@link #objeto()} sem rodar o corpo. */
        ENTREGUE,
        /** Pedido aninhado no corrigir: devolver {@link #objeto()} (o chunk em construcao) sem rodar o corpo. */
        DEVOLVER,
        /** O pedido entregue foi cancelado antes do comeco: nao carregou ({@link #objeto()} e null). */
        CANCELADO
    }

    private static final Bilhete[] SEM_ENTRADA = new Bilhete[Executa.values().length];

    static {
        for (Executa e : Executa.values()) {
            SEM_ENTRADA[e.ordinal()] = new Bilhete(Acao.EXECUTAR, e, null, null, false);
        }
    }

    private final Acao acao;
    private final Executa motivo;
    private final Entrada entrada;
    private final Object objeto;
    private final boolean releiaMapa;

    private Bilhete(Acao acao, Executa motivo, Entrada entrada, Object objeto, boolean releiaMapa) {
        this.acao = acao;
        this.motivo = motivo;
        this.entrada = entrada;
        this.objeto = objeto;
        this.releiaMapa = releiaMapa;
    }

    static Bilhete executar(Executa motivo, Entrada minha) {
        return minha == null ? SEM_ENTRADA[motivo.ordinal()] : new Bilhete(Acao.EXECUTAR, motivo, minha, null, false);
    }

    static Bilhete entregue(Object objeto) {
        return new Bilhete(Acao.ENTREGUE, Executa.ENTREGUE, null, objeto, false);
    }

    static Bilhete devolver(Object objeto) {
        return new Bilhete(Acao.DEVOLVER, Executa.ANINHADO, null, objeto, false);
    }

    static Bilhete cancelado() {
        return new Bilhete(Acao.CANCELADO, Executa.CANCELADO, null, null, false);
    }

    /** Copia deste bilhete com "releia o mapa" (so as voltas). Instancia nova: o bilhete compartilhado nunca muda. */
    Bilhete comReleitura() {
        return new Bilhete(acao, motivo, entrada, objeto, true);
    }

    /** O que fazer. */
    public Acao acao() {
        return acao;
    }

    /** Por que (quem executa). */
    public Executa motivo() {
        return motivo;
    }

    /** O objeto a devolver (ENTREGUE, DEVOLVER), ou null. */
    public Object objeto() {
        return objeto;
    }

    /**
     * "Releia o mapa": a thread esperou (fila do dreno, portao do B) antes de receber EXECUTAR. E o bilhete das voltas
     * ({@link Executa#VOLTA_PRAZO}, {@link Executa#VOLTA_PARADA}, {@link Executa#VOLTA_REBAIXOU}, {@link Executa#TRAVA}, e o
     * {@link Executa#ERRO_NOSSO} que cair numa volta). O "nao esta no mapa" que o involucro leu antes de
     * {@link PortaMundo#entrada} pode ter ficado velho: a principal (ou uma excecao) pode ter carregado o chunk nesse meio
     * tempo. O involucro TEM de ler o mapa de novo antes de carregar; se o chunk ja esta la, segue o ramo "ja no mapa" de
     * hoje (devolve o objeto do mapa) e nao carrega. O bilhete continua indo a {@link PortaMundo#saida}.
     */
    public boolean releiaMapa() {
        return releiaMapa;
    }

    /** Este bilhete registrou uma entrada da propria thread (a saida a tira). */
    public boolean temEntrada() {
        return entrada != null;
    }

    Entrada entrada() {
        return entrada;
    }

    @Override
    public String toString() {
        return acao + "/" + motivo + (releiaMapa ? " releia-o-mapa" : "") + (entrada != null ? " " + entrada : "");
    }
}
