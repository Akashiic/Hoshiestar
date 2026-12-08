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

import hoshiestar.ponte21.ErroDoJogo;
import hoshiestar.ponte21.JogoPorta;
import hoshiestar.ponte21.PortaPonte;
import hoshiestar.ponte21.Ticket;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A porta vista pelo bytecode 52 (Degrau C, passo 5): implementa {@link PortaPonte} (interface 52, so JDK) sobre o
 * nucleo ({@link Portas}, {@link PortaMundo}). Sem Minecraft: o jogo entra so por {@link JogoPorta}, que o codigo 52
 * (hoshiestar.porta.JogoPortaMc) implementa. Cada metodo e uma chamada fina ao nucleo; nenhuma trava propria. Carregada
 * por nome e reflexao ({@code Class.forName}), nunca citada no bytecode 52 (docs/13 §12.5: escolha do passo 5 = os
 * adaptadores que citam o Minecraft ficam em 52; nenhum codigo 65 cita classe do Minecraft, entao nao ha SpecialSource
 * nem verificador de nomes MCP para o pacote 65).
 */
public final class PontePortaImpl implements PortaPonte {

    private volatile Portas portas;

    /** Construtor sem argumentos: a fachada 52 cria a classe por reflexao. */
    public PontePortaImpl() {
    }

    @Override
    public void iniciar(JogoPorta jogo) {
        QuemE quem = new QuemE() {
            @Override
            public boolean principal() {
                return Thread.currentThread() == jogo.threadPrincipal();
            }

            @Override
            public boolean threadDeES() {
                return Thread.currentThread().getName().startsWith(QuemEPadrao.PREFIXO_ES);
            }

            @Override
            public boolean seguraGerenciador() {
                Object g = jogo.gerenciadorDePlugins();
                return g != null && Thread.holdsLock(g);
            }

            @Override
            public Thread threadPrincipal() {
                return jogo.threadPrincipal();
            }
        };
        portas = new Portas(quem, new TravaPorMX(quem), Relogio.SISTEMA, jogo::aviso);
        this.jogo = jogo;
    }

    private volatile JogoPorta jogo;

    /** Os mundos do nucleo (para testes e comando). */
    public Portas portas() {
        return portas;
    }

    @Override
    public Object novoMundo(String nome, String modo, long avisoEsperaMs, long prazoMs, long recuoMs, boolean travaNaoEntrega,
            boolean aninhadoGeracaoErro, boolean aninhadoEtapa2Devolver, Object mundoDoJogo) {
        Modo m = Modo.de(modo);
        if (m == null) {
            throw new IllegalArgumentException("modo da porta desconhecido: " + modo);
        }
        JogoPorta j = jogo;
        WeakReference<Object> ref = new WeakReference<>(mundoDoJogo);
        GuardaB guarda = () -> {
            Object w = ref.get();
            if (w != null) {
                j.guardaB(w);
            }
        };
        CargaNaPrincipal carga = (x, z) -> {
            Object w = ref.get();
            if (w == null) {
                return null; // mundo ja coletado: nada a carregar
            }
            try {
                return j.carregarNaPrincipal(w, x, z);
            } catch (Throwable t) {
                throw new ErroDoJogo(t); // o nucleo o relanca na thread que pediu; o gancho tira a marca (GanchosPorta.entradaCps)
            }
        };
        Parametros p = new Parametros(avisoEsperaMs, prazoMs, recuoMs, travaNaoEntrega, aninhadoGeracaoErro, aninhadoEtapa2Devolver);
        return portas.novoMundo(nome, m, p, guarda, carga);
    }

    @Override
    public boolean removerMundo(Object mundo) {
        PortaMundo m = (PortaMundo) mundo;
        Map<String, Long> foto = m.contadores().foto();
        if (!foto.isEmpty() && jogo != null) { // os contadores do mundo que descarrega nao somem sem rastro (medicao do passo 6)
            jogo.aviso("porta: mundo " + m.nome + " descarregado; contadores finais: " + foto, null);
        }
        return portas.removerMundo(m);
    }

    private static Ticket paraTicket(Ticket t, PortaMundo m, Bilhete b, boolean corpo) {
        if (corpo) {
            t.bilheteCorpo = b;
        } else {
            t.bilhete = b;
        }
        if (!corpo || b.acao() != Bilhete.Acao.EXECUTAR) {
            t.acao = switch (b.acao()) {
                case EXECUTAR -> Ticket.EXECUTAR;
                case ENTREGUE -> Ticket.ENTREGUE;
                case DEVOLVER -> Ticket.DEVOLVER;
                case CANCELADO -> Ticket.CANCELADO;
            };
            t.objeto = b.objeto();
        }
        if (!corpo) {
            t.releia = b.releiaMapa();
        }
        return t;
    }

    @Override
    public Ticket entrada(Object mundo, int x, int z, boolean sincrona, Object runnable) {
        PortaMundo m = (PortaMundo) mundo;
        Ticket t = new Ticket();
        t.mundo = m;
        return paraTicket(t, m, m.entrada(x, z, sincrona, runnable), false);
    }

    @Override
    public Ticket corpo(Object mundo, Ticket t, int x, int z, Object objeto, int lugar) {
        PortaMundo m = (PortaMundo) mundo;
        Ticket r = t;
        if (r == null) {
            r = new Ticket();
            r.mundo = m;
        }
        return paraTicket(r, m, m.comecoCorpo(x, z, objeto, PortaMundo.Lugar.values()[lugar]), true);
    }

    @Override
    public void saida(Ticket t) {
        if (t == null || !(t.mundo instanceof PortaMundo m)) {
            return;
        }
        // pilha: o corpo (entrada criada depois) sai primeiro, depois a da entrada
        if (t.bilheteCorpo instanceof Bilhete bc) {
            t.bilheteCorpo = null;
            m.saida(bc);
        }
        if (t.bilhete instanceof Bilhete b) {
            t.bilhete = null;
            m.saida(b);
        }
    }

    @Override
    public void objetoMontado(Object mundo, int x, int z, Object objeto) {
        ((PortaMundo) mundo).objetoMontado(x, z, objeto);
    }

    @Override
    public void vaiPublicar(Object mundo, int x, int z, boolean ocupadaPorOutro) {
        ((PortaMundo) mundo).vaiPublicar(x, z, ocupadaPorOutro);
    }

    @Override
    public void pronto(Object mundo, int x, int z) {
        ((PortaMundo) mundo).pronto(x, z);
    }

    @Override
    public void descarregando(Object mundo, int x, int z) {
        ((PortaMundo) mundo).descarregando(x, z);
    }

    @Override
    public void fora(Object mundo, int x, int z) {
        ((PortaMundo) mundo).fora(x, z);
    }

    @Override
    public int cancelar(Object mundo, int x, int z, Object runnable) {
        return ((PortaMundo) mundo).cancelar(x, z, runnable);
    }

    @Override
    public boolean emDescarga(Object mundo, int x, int z) {
        Entrada e = ((PortaMundo) mundo).entradaDe(x, z);
        return e != null && e.estado() == Estado.DESCARREGANDO;
    }

    // ---- texto dos comandos -------------------------------------------------------------------------------------------

    @Override
    public List<String> estado() {
        List<String> o = new ArrayList<>();
        Portas p = portas;
        if (p == null) {
            o.add("  porta (pacote 65): ainda nao iniciada");
            return o;
        }
        for (PortaMundo m : p.mundos()) {
            StringBuilder sb = new StringBuilder("  mundo ").append(m.nome).append(": modo ").append(m.modo().name().toLowerCase());
            if (!m.motivoModo().isEmpty()) {
                sb.append(" (").append(m.motivoModo()).append(')');
            }
            sb.append("; registro ").append(m.tamanhoRegistro()).append(", fila ").append(m.tamanhoFila());
            o.add(sb.toString());
            Map<String, Long> foto = m.contadores().foto();
            o.add("    contadores: " + (foto.isEmpty() ? "(todos zero)" : foto.toString()));
        }
        if (p.mundos().isEmpty()) {
            o.add("  nenhum mundo registrado na porta (nenhum chunk foi pedido ainda, ou nenhum mundo coberto)");
        }
        return o;
    }

    @Override
    public List<String> pilhas(int n) {
        List<String> o = new ArrayList<>();
        Portas p = portas;
        if (p == null) {
            return o;
        }
        for (PortaMundo m : p.mundos()) {
            for (Amostras.Tipo tipo : Amostras.Tipo.values()) {
                long vistos = m.amostras().vistos(tipo);
                if (vistos == 0) {
                    continue;
                }
                List<Amostras.Amostra> am = m.amostras().de(tipo);
                o.add("  mundo " + m.nome + " " + tipo.name().toLowerCase() + ": " + vistos + " visto(s), " + am.size() + " amostra(s) guardada(s)");
                int k = 0;
                for (Amostras.Amostra a : am) {
                    if (k++ >= n) {
                        break;
                    }
                    o.add("    (" + a.x() + ", " + a.z() + ") na thread " + a.thread());
                    for (StackWalker.StackFrame f : a.quadros()) {
                        o.add("      " + f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber());
                    }
                }
            }
        }
        if (o.isEmpty()) {
            o.add("  nenhuma amostra de pilha guardada (nada aninhado, cruzado, por cima nem de fora da principal foi visto)");
        }
        return o;
    }

    @Override
    public List<String> quem(int x, int z) {
        List<String> o = new ArrayList<>();
        Portas p = portas;
        if (p == null) {
            return o;
        }
        for (PortaMundo m : p.mundos()) {
            Entrada e = m.entradaDe(x, z);
            if (e == null) {
                o.add("  mundo " + m.nome + ": nenhuma thread esta carregando ou pediu (" + x + ", " + z + ")");
                continue;
            }
            o.add("  mundo " + m.nome + ": " + e);
            StackTraceElement[] st = e.dono.getStackTrace();
            for (int i = 0; i < st.length && i < 12; i++) {
                o.add("      " + st[i]);
            }
        }
        return o;
    }

    @Override
    public long contador(Object mundo, String nome) {
        PortaMundo m = (PortaMundo) mundo;
        try {
            if (nome.startsWith("executa.")) {
                return m.contadores().executa(Executa.valueOf(nome.substring(8).toUpperCase()));
            }
            return m.contadores().valor(Contador.valueOf(nome.toUpperCase()));
        } catch (IllegalArgumentException e) {
            return -1;
        }
    }
}
