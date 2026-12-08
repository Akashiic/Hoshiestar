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

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * O que e comum a todos os mundos (docs/13 §3.2, §3.3, §4): "quem e esta thread", "segura trava?", o relogio, o log, a
 * bandeira de parada (excecao (c)), a marca "o primeiro tick acabou", o estado por thread e a lista de mundos. A regra
 * "quem executa" fica aqui, num lugar so ({@link #quemExecuta}; pendencia 32).
 * <p>
 * Sem trava: as bandeiras sao volateis e so sobem (false -> true); a lista de mundos e copy-on-write.
 */
public final class Portas {

    private final QuemE quem;
    private final SeguraTrava trava;
    private final Relogio relogio;
    private final Diario diario;
    private final CopyOnWriteArrayList<PortaMundo> mundos = new CopyOnWriteArrayList<>();
    private final ThreadLocal<PilhaThread> pilhas = ThreadLocal.withInitial(PilhaThread::new);
    private volatile boolean parada;
    private volatile boolean primeiroTickFeito;
    private volatile GanchoTeste gancho;

    /** Todas as dependencias sao obrigatorias (o jogo real e do passo 5; nos testes, falsos). */
    public Portas(QuemE quem, SeguraTrava trava, Relogio relogio, Diario diario) {
        if (quem == null || trava == null || relogio == null || diario == null) {
            throw new IllegalArgumentException("Portas: dependencia nula");
        }
        this.quem = quem;
        this.trava = trava;
        this.relogio = relogio;
        this.diario = diario;
    }

    /** Cria e registra a porta de um mundo. Qualquer thread (no servidor: a principal, ao carregar o mundo). */
    public PortaMundo novoMundo(String nome, Modo modo, Parametros parametros, GuardaB guarda, CargaNaPrincipal carga) {
        PortaMundo m = new PortaMundo(this, nome, modo, parametros, guarda, carga);
        mundos.add(m);
        return m;
    }

    /**
     * Tira o mundo da lista (descarga de dimensao; passo 5, pendencia 36g): senao a lista so cresce. Pedido ainda NA_FILA
     * e acordado (rebaixa o mundo para contar e a thread volta ao caminho de hoje). Qualquer thread.
     *
     * @return true se o mundo estava na lista
     */
    public boolean removerMundo(PortaMundo m) {
        boolean tirou = mundos.remove(m);
        if (tirou) {
            m.rebaixar(Modo.CONTAR, "mundo descarregado");
        }
        return tirou;
    }

    /** Os mundos registrados (foto). */
    public List<PortaMundo> mundos() {
        return List.copyOf(mundos);
    }

    /**
     * Excecao (c): levanta a bandeira "parada em curso". Qualquer thread; pode ser chamada mais de uma vez (stopServer e
     * o script de reinicio): TODA chamada escreve a bandeira e varre as filas de todos os mundos, e so volta depois de
     * varrer todas (uma segunda chamada nao volta antes de a primeira acabar de varrer: sem atalho "ja levantada"; a troca
     * de cada pedido e atomica, entao varrer de novo nao acorda ninguem duas vezes). Depois dela nenhum pedido novo espera,
     * e todo pedido ainda NA_FILA e acordado (volta pela guarda do B e carrega na propria thread). Pedido ja EM_EXECUCAO na
     * principal nao e acordado: termina la.
     * <p>
     * Ordem: a bandeira (volatil) e escrita ANTES de varrer as filas; a thread de fora enfileira (escrita volatil da
     * fila) ANTES de reler a bandeira. Assim pelo menos um dos dois ve o outro: nenhum pedido fica esperando sem ser visto.
     */
    public void levantarParada() {
        parada = true;
        for (PortaMundo m : mundos) {
            m.acordarFila(Pedido.DESISTIU_PARADA, Contador.ACORDADOS_PARADA);
        }
    }

    /** A bandeira de parada esta levantada. */
    public boolean paradaEmCurso() {
        return parada;
    }

    /** Fim do primeiro tick (a partir dai ha dreno; antes, principal/corrigir tratam a thread de fora como contar). */
    public void fimDoPrimeiroTick() {
        primeiroTickFeito = true;
    }

    /** O primeiro tick ja acabou. */
    public boolean primeiroTickFeito() {
        return primeiroTickFeito;
    }

    /** So testes: ponto de observacao (null = nenhum). */
    public void definirGancho(GanchoTeste g) {
        gancho = g;
    }

    /**
     * "Quem executa" a carga pedida pela thread atual neste mundo (docs/13 §3.2, §3.3). Devolve null quando a thread deve
     * ENTREGAR ao dreno e esperar. Ordem: principal; excecoes (a), (b), (c); modo contar; antes do primeiro tick; recuo;
     * A10 (so com {@code trava_nao_entrega}, e so aqui, porque a consulta custa ~60 us).
     */
    Executa quemExecuta(PortaMundo m, PilhaThread pt) {
        if (quem.principal()) {
            return Executa.PRINCIPAL;
        }
        if (quem.threadDeES()) {
            return Executa.ES;
        }
        if (quem.seguraGerenciador()) {
            return Executa.GERENCIADOR;
        }
        if (parada) {
            return Executa.PARADA;
        }
        if (m.modo() == Modo.CONTAR) {
            return Executa.CONTAR;
        }
        if (!primeiroTickFeito) {
            return Executa.BOOT;
        }
        if (pt.emRecuo) {
            if (relogio.nanos() - pt.recuoAte < 0) {
                return Executa.RECUO;
            }
            pt.emRecuo = false;
        }
        if (m.parametros().travaNaoEntrega() && trava.seguraMonitor()) {
            return Executa.TRAVA;
        }
        return null;
    }

    PilhaThread pilha() {
        return pilhas.get();
    }

    void gancho(GanchoTeste.Ponto ponto, PortaMundo m, int x, int z) {
        GanchoTeste g = gancho;
        if (g != null) {
            g.em(ponto, m, x, z);
        }
    }

    QuemE quem() {
        return quem;
    }

    SeguraTrava trava() {
        return trava;
    }

    Relogio relogio() {
        return relogio;
    }

    Diario diario() {
        return diario;
    }
}
