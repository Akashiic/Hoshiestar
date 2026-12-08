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
import hoshiestar.embutidos.Correcoes;
import hoshiestar.ponte21.JogoPorta;
import hoshiestar.ponte21.PortaPonte;
import hoshiestar.ponte21.Ticket;
import hoshiestar.teste.Verifica;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Degrau C, passo 5: os ganchos ({@link GanchosPorta}) com o nucleo REAL (pacote 65, classes do javac 21) e um jogo falso, sem
 * Minecraft. Roda de dois jeitos (argumento): {@code normal} (pacote 65 no classpath) e {@code sem21} (sem ele: a porta nao
 * liga e nenhum gancho faz nada). Cobre: pendencia 36b (gancho antes do registro nao liga), modo contar (caminho normal,
 * aninhado, cruzado, publicacao por cima, ramo null da CIP, thread de regiao chegando por fora, regenerateChunk), mundo que
 * descarrega, modo forte limitado a contar, erro nosso que nao chega ao jogo e o texto de {@code estado}, {@code pilhas} e
 * {@code quem}. {@code TesteGanchosPorta <normal|sem21> <pasta de trabalho>}.
 */
public final class TesteGanchosPorta {

    static final Charset UTF8 = Charset.forName("UTF-8");
    static Verifica v;

    /** Um "mundo" do jogo falso. */
    static final class Mundo {
        final int dim;
        final String nome;
        final boolean quebrado;

        Mundo(int dim, String nome, boolean quebrado) {
            this.dim = dim;
            this.nome = nome;
            this.quebrado = quebrado;
        }
    }

    /** O jogo falso. */
    static final class JogoFalso implements JogoPorta {
        volatile Thread principal = Thread.currentThread();
        final AtomicInteger guardas = new AtomicInteger();
        final AtomicInteger cargas = new AtomicInteger();
        final AtomicInteger avisos = new AtomicInteger();

        @Override
        public Thread threadPrincipal() {
            return principal;
        }

        @Override
        public Object gerenciadorDePlugins() {
            return null;
        }

        @Override
        public void guardaB(Object mundo) {
            guardas.incrementAndGet();
        }

        @Override
        public Object carregarNaPrincipal(Object mundo, int x, int z) {
            cargas.incrementAndGet();
            return null;
        }

        @Override
        public int dimensao(Object mundo) {
            Mundo m = (Mundo) mundo;
            if (m.quebrado) {
                throw new IllegalStateException("jogo falso quebrado de proposito");
            }
            return m.dim;
        }

        @Override
        public String nomeDoMundo(Object mundo) {
            return ((Mundo) mundo).nome;
        }

        @Override
        public void aviso(String texto, Throwable erro) {
            avisos.incrementAndGet();
        }
    }

    public static void main(String[] args) throws Exception {
        String modo = args[0];
        File base = new File(args[1]);
        base.mkdirs();
        v = new Verifica("TesteGanchosPorta " + modo);
        try {
            boolean desligado = modo.equals("desligado");
            Files.write(new File("hoshiestar.yml").toPath(), ("porta:\n  ligado: " + !desligado + "\nj21:\n  ligado: true\n").getBytes(UTF8));
            HoshiestarConfig cfg = HoshiestarConfig.carregarPadrao();
            JogoFalso jogo = new JogoFalso();
            Mundo w = new Mundo(0, "world", false);
            if (desligado) {
                RegistroPorta.registrar(cfg, Correcoes.novoParaTeste());
                tudoDesligado(jogo, w);
                v.fim();
                return;
            }
            antesDoRegistro(jogo, w, modo);
            RegistroPorta.registrar(cfg, Correcoes.novoParaTeste());
            if (modo.equals("sem21")) {
                semPacote21(jogo, w);
            } else {
                depoisDoRegistro(jogo, w, base);
            }
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }

    // ---- obrigacao 7: desligado = nenhum gancho faz nada ---------------------------------------------------------------

    /**
     * {@code porta.ligado: false}. Todo gancho publico, chamado COM a fachada e o jogo instalados e o pacote 65 no classpath, nao
     * cria mundo, nao conta erro e nao toca na fachada: a defesa de dentro do {@code GanchosPorta} vale sozinha, sem a guarda de quem
     * chama (os patches). Depois, sem nada instalado: nenhum gancho carrega a fachada nem o jogo real (o ouvinte do EVENT_BUS).
     */
    static void tudoDesligado(JogoFalso jogo, Mundo w) throws Exception {
        v.sim(!Porta.LIGADO, "desligado: Porta.LIGADO e falso");
        v.sim(!Porta.naoLiga(), "desligado: naoLiga() e falso (por isso o gancho nao pode so olhar naoLiga())");
        PortaPonte p = novaPonte();
        GanchosPorta.instalarParaTeste(jogo, p);
        todosOsGanchos(w);
        v.igual(0, GanchosPorta.mundosConhecidos(), "desligado: nenhum mundo entrou na porta");
        v.igual(0L, GanchosPorta.errosDeGancho(), "desligado: nenhum erro nosso");
        Object portas = p.getClass().getMethod("portas").invoke(p);
        v.igual(0, ((List<?>) portas.getClass().getMethod("mundos").invoke(portas)).size(), "desligado: nenhum PortaMundo no nucleo");
        v.igual(0, jogo.avisos.get(), "desligado: nenhum aviso");
        v.sim(GanchosPorta.entradaCps(w, 1, 1, true, null) == null && GanchosPorta.etapa2(w, 1, 1, new Object()) == null, "desligado: entrada e etapa2 devolvem null (nada a tirar no finally)");
        // sem nada instalado: a fachada e o jogo real nao sao carregados por gancho nenhum
        GanchosPorta.instalarParaTeste(null, null);
        todosOsGanchos(w);
        String estado = String.join(" | ", GanchosPorta.info().estado());
        v.sim(estado.contains("porta.ligado: false") && !estado.contains("nao carregou") && !estado.contains("fachada ativa"),
            "desligado: nenhum gancho tentou carregar a fachada nem o jogo real: " + estado);
        v.igual(0, GanchosPorta.mundosConhecidos(), "desligado: nenhum mundo (sem fachada)");
    }

    static void todosOsGanchos(Mundo w) {
        Object o = new Object();
        GanchosPorta.entradaCps(w, 1, 1, true, null);
        GanchosPorta.entradaCw(w, 1, 1);
        GanchosPorta.corpoCw(null, 1, 1);
        GanchosPorta.etapa2(w, 1, 1, o);
        GanchosPorta.corpoOriginal(w, 1, 1);
        GanchosPorta.vaiPublicar(w, 1, 1, true);
        GanchosPorta.pronto(w, 1, 1);
        GanchosPorta.objetoMontado(w, 1, 1, o);
        GanchosPorta.objetoMontado(w, 1, 1, null);
        GanchosPorta.descarregando(w, 1, 1);
        GanchosPorta.fora(w, 1, 1);
        GanchosPorta.cancelar(w, 1, 1, o);
        GanchosPorta.vchmAdd(w, 1, 1, o, new Object());
        GanchosPorta.vchmRemove(w, 1, 1);
        GanchosPorta.saida(null);
        GanchosPorta.mundoDescarregado(w);
    }

    static PortaPonte novaPonte() throws Exception {
        return (PortaPonte) Class.forName("hoshiestar.j21.porta.PontePortaImpl").getDeclaredConstructor().newInstance();
    }

    // ---- pendencia 36b ------------------------------------------------------------------------------------------------

    /** Antes do registro do boot: a porta NAO liga (falha fechada), mesmo com a fachada e o jogo ja instalados. */
    static void antesDoRegistro(JogoFalso jogo, Mundo w, String modo) throws Exception {
        v.sim(Porta.LIGADO, "o hoshiestar.yml da pasta de trabalho ligou a porta (Porta.LIGADO)");
        v.sim(Porta.naoLiga(), "(36b) antes do registro do boot: Porta.naoLiga() e verdadeiro (nao liga)");
        v.sim(Porta.motivoNaoLiga() != null && Porta.motivoNaoLiga().contains("registro do boot"), "(36b) o motivo diz que o registro nao rodou: " + Porta.motivoNaoLiga());
        v.sim(Porta.LIGADO && Porta.naoLiga() && !(Porta.LIGADO && !Porta.naoLiga()), "(36b) a condicao dos patches (LIGADO && !naoLiga) e falsa antes do registro");
        if (modo.equals("normal")) {
            GanchosPorta.instalarParaTeste(jogo, novaPonte()); // ate com tudo instalado, o gancho nao pode rodar
        }
        Ticket t = GanchosPorta.entradaCps(w, 1, 1, true, null);
        v.sim(t == null, "(36b) entradaCps antes do registro: nada (null)");
        v.sim(GanchosPorta.etapa2(w, 1, 1, new Object()) == null, "(36b) etapa2 antes do registro: nada");
        GanchosPorta.corpoOriginal(w, 1, 1);
        GanchosPorta.vaiPublicar(w, 1, 1, true);
        GanchosPorta.pronto(w, 1, 1);
        GanchosPorta.descarregando(w, 1, 1);
        GanchosPorta.vchmAdd(w, 1, 1, new Object(), new Object());
        v.igual(0, GanchosPorta.mundosConhecidos(), "(36b) antes do registro nenhum mundo foi criado");
        v.igual(0L, GanchosPorta.vchmAdds(), "(36b) antes do registro a fachada VCHM nao contou");
        v.igual(0, jogo.avisos.get() + jogo.cargas.get() + jogo.guardas.get(), "(36b) antes do registro o jogo nao foi tocado");
        String est = String.join("\n", GanchosPorta.info().estado());
        v.sim(est.contains("mundos conhecidos 0"), "(36b) o estado mostra que nenhum mundo foi criado: " + est);
    }

    /** Sem o pacote 65: a porta recusa ligar, com o motivo, e nenhum gancho faz nada. */
    static void semPacote21(JogoFalso jogo, Mundo w) throws Exception {
        v.sim(Porta.naoLiga(), "(sem21) a porta nao liga");
        v.sim(Porta.motivoNaoLiga() != null && Porta.motivoNaoLiga().contains("ausente ou nao carregou"), "(sem21) motivo: " + Porta.motivoNaoLiga());
        v.sim(GanchosPorta.entradaCps(w, 2, 2, true, null) == null, "(sem21) entradaCps: nada");
        v.igual(0, GanchosPorta.mundosConhecidos(), "(sem21) nenhum mundo criado");
        String est = String.join("\n", GanchosPorta.info().estado());
        v.sim(est.contains("a porta nao liga"), "(sem21) o estado diz que a porta nao liga: " + est);
        String quem = String.join("\n", ComandoPorta.executar(new String[] {"quem", "0", "0"}, new int[] {0}, new String[] {"world"}, Porta.parametros(), Porta.recusas(), null, GanchosPorta.info()));
        v.sim(quem.contains("porta quem (0, 0)") && quem.contains("a porta nao liga"), "(sem21) 'porta quem 0 0' responde mesmo assim: " + quem);
    }

    // ---- modo contar --------------------------------------------------------------------------------------------------

    static long c(Ticket t, String nome) {
        PortaPonte p = null;
        try {
            p = (PortaPonte) pontePrivada();
        } catch (Exception e) {
            v.erro("ponte", e);
        }
        return p.contador(t.mundo, nome);
    }

    static Object pontePrivada() throws Exception {
        java.lang.reflect.Field f = GanchosPorta.class.getDeclaredField("ponte");
        f.setAccessible(true);
        return f.get(null);
    }

    static void depoisDoRegistro(final JogoFalso jogo, final Mundo w, File base) throws Exception {
        v.sim(!Porta.naoLiga(), "depois do registro, com o pacote 65: Porta.naoLiga() e falso");
        // a fachada real do jogo nao existe aqui (JogoPortaMc cita o Minecraft): sem instalar, o gancho nao lanca e nao faz nada
        GanchosPorta.instalarParaTeste(null, null);
        v.sim(GanchosPorta.entradaCps(w, 1, 1, true, null) == null && GanchosPorta.errosDeGancho() == 0,
                "sem JogoPortaMc no classpath a fachada nao carrega: o gancho nao lanca, nao conta erro (so loga) e nao faz nada");
        String semFachada = String.join("\n", GanchosPorta.info().estado());
        v.sim(semFachada.contains("a fachada da porta nao carregou"), "o estado diz que a fachada nao carregou: " + semFachada);
        GanchosPorta.instalarParaTeste(jogo, novaPonte());

        // S1 caminho normal sincrono: CPS.loadChunk -> originalLoadChunk
        Ticket t1 = GanchosPorta.entradaCps(w, 1, 1, true, null);
        v.sim(t1 != null && !GanchosPorta.desvia(t1) && !GanchosPorta.releia(t1), "(contar) entrada: executa aqui, nao manda reler o mapa");
        GanchosPorta.corpoOriginal(w, 1, 1);
        GanchosPorta.vaiPublicar(w, 1, 1, false);
        GanchosPorta.pronto(w, 1, 1);
        GanchosPorta.saida(t1);
        v.igual(1L, c(t1, "pedidos"), "(normal) 1 pedido");
        v.igual(0L, c(t1, "aninhado") + c(t1, "cruzado") + c(t1, "publicacao_por_cima") + c(t1, "sem_entrada") + c(t1, "anomalia_pilha") + c(t1, "anomalia_ordem"),
                "(normal) o caminho normal nunca e visto como aninhado, cruzado, por cima, sem entrada nem anomalia");
        v.igual(1L, c(t1, "executa.principal"), "(normal) a principal executa aqui");
        v.sim(String.join("\n", GanchosPorta.info().estado()).contains("registro 0, fila 0"), "(normal) registro vazio depois da saida");

        // S2 aninhado: o pedido do mesmo chunk, na mesma thread, dentro do corpo (modo contar: executa como hoje e conta)
        Ticket t2 = GanchosPorta.entradaCps(w, 2, 2, true, null);
        GanchosPorta.corpoOriginal(w, 2, 2);
        Ticket n2 = GanchosPorta.entradaCps(w, 2, 2, true, null);
        v.sim(n2 != null && !GanchosPorta.desvia(n2), "(aninhado) em contar o pedido aninhado executa (como hoje), nao devolve nada");
        GanchosPorta.corpoOriginal(w, 2, 2);
        GanchosPorta.vaiPublicar(w, 2, 2, false);
        GanchosPorta.pronto(w, 2, 2);
        GanchosPorta.saida(n2);
        GanchosPorta.vaiPublicar(w, 2, 2, false);
        GanchosPorta.pronto(w, 2, 2);
        GanchosPorta.saida(t2);
        v.igual(1L, c(t2, "aninhado"), "(aninhado) conta 1");
        v.sim(String.join("\n", GanchosPorta.info().pilhas(2)).contains("aninhado: 1 visto"), "(aninhado) ha amostra de pilha");
        v.sim(String.join("\n", GanchosPorta.info().estado()).contains("registro 0, fila 0"), "(aninhado) registro vazio depois das duas saidas");

        // S3 aninhado na etapa 2 (callStage2 do tick, entrada criada pelo proprio corpo, com finally)
        Object chunk3 = new Object();
        Ticket e3 = GanchosPorta.etapa2(w, 3, 3, chunk3);
        v.sim(e3 != null, "(etapa 2) o tick sem entrada cria a propria (o finally de callStage2 a tira)");
        long aninhadosAntes = c(e3, "aninhado");
        Ticket n3 = GanchosPorta.entradaCps(w, 3, 3, true, null);
        v.igual(aninhadosAntes + 1, c(n3, "aninhado"), "(etapa 2) pedido do mesmo chunk dentro de callStage2: aninhado");
        GanchosPorta.saida(n3);
        GanchosPorta.vaiPublicar(w, 3, 3, false);
        GanchosPorta.pronto(w, 3, 3);
        GanchosPorta.saida(e3);
        v.sim(String.join("\n", GanchosPorta.info().estado()).contains("registro 0, fila 0"), "(etapa 2) o finally tirou a entrada");

        // S4 cruzado: outra thread pede o chunk que esta sendo carregado
        Ticket t4 = GanchosPorta.entradaCps(w, 4, 4, true, null);
        GanchosPorta.corpoOriginal(w, 4, 4);
        final AtomicReference<Ticket> doutra = new AtomicReference<Ticket>();
        Thread outra = new Thread(new Runnable() {
            @Override
            public void run() {
                Ticket x = GanchosPorta.entradaCps(w, 4, 4, true, null);
                doutra.set(x);
                GanchosPorta.corpoOriginal(w, 4, 4);
                GanchosPorta.saida(x);
            }
        }, "porta-teste-outra");
        outra.start();
        outra.join(5000);
        v.sim(!outra.isAlive() && doutra.get() != null, "(cruzado) a outra thread nao espera (em contar executa na hora)");
        v.igual(1L, c(t4, "cruzado"), "(cruzado) conta 1");
        v.igual(aninhadosAntes + 1, c(t4, "aninhado"), "(cruzado) nao e aninhado (o contador de aninhado nao subiu)");
        GanchosPorta.vaiPublicar(w, 4, 4, false);
        GanchosPorta.pronto(w, 4, 4);
        GanchosPorta.saida(t4);

        // S5 publicacao por cima
        GanchosPorta.vaiPublicar(w, 5, 5, true);
        Ticket t5 = GanchosPorta.entradaCps(w, 9, 9, true, null);
        GanchosPorta.saida(t5);
        v.igual(1L, c(t5, "publicacao_por_cima"), "(por cima) vaiPublicar com a coordenada ocupada conta 1");
        v.sim(String.join("\n", GanchosPorta.info().pilhas(2)).contains("publicacao_por_cima: 1 visto"), "(por cima) com amostra de pilha");

        // S6 ramo null da CIP e thread de regiao chegando por fora: sem involucro, fora da principal
        final int guardasAntes = jogo.guardas.get();
        Thread regiao = new Thread(new Runnable() {
            @Override
            public void run() {
                GanchosPorta.corpoOriginal(w, 6, 6); // originalLoadChunk direto (ramo null da CIP, ou mod): sem entrada de involucro
                GanchosPorta.vaiPublicar(w, 6, 6, false);
                GanchosPorta.pronto(w, 6, 6);
            }
        }, "Regiao-1-teste");
        regiao.start();
        regiao.join(5000);
        v.igual(1L, c(t5, "original_direto_fora_da_principal"), "(regiao) a carga por fora conta como violacao da porta (original direto fora da principal)");
        String pilR = String.join("\n", GanchosPorta.info().pilhas(16));
        v.sim(pilR.contains("fora_da_principal:") && pilR.contains("na thread Regiao-1-teste"), "(regiao) com amostra de pilha, na thread da regiao");
        v.igual(guardasAntes, jogo.guardas.get(), "(regiao) a porta nao chamou a guarda do B (nem o contador dele): so conta a violacao dela");
        // a principal chamando originalLoadChunk sem involucro (callStage2 do tick, ramo null) nao e violacao
        GanchosPorta.corpoOriginal(w, 7, 7);
        GanchosPorta.pronto(w, 7, 7);
        v.igual(1L, c(t5, "original_direto_fora_da_principal"), "(ramo null na principal) nao conta violacao");
        v.sim(String.join("\n", GanchosPorta.info().estado()).contains("registro 0, fila 0"), "(ramo null) a entrada sem finally saiu no pronto");

        // S7 regenerateChunk: publica por cima do velho, sem entrada
        long antes = c(t5, "publicacao_por_cima");
        GanchosPorta.vaiPublicar(w, 8, 8, true);
        GanchosPorta.pronto(w, 8, 8);
        v.igual(antes + 1, c(t5, "publicacao_por_cima"), "(regenerateChunk) publicar por cima do velho e contado");

        // S8 a fachada VCHM (segundo controle) e a saida fora do caminho 4
        Object velho = new Object();
        GanchosPorta.vchmAdd(w, 10, 10, null, velho);
        GanchosPorta.vchmAdd(w, 10, 10, velho, new Object());
        GanchosPorta.vchmAdd(w, 10, 10, velho, velho);
        v.igual(3L, GanchosPorta.vchmAdds(), "(vchm) 3 add");
        v.igual(1L, GanchosPorta.vchmSobre(), "(vchm) 1 add sobre OUTRO objeto (o mesmo objeto e o vazio nao contam)");
        GanchosPorta.vchmRemove(w, 11, 11);
        v.igual(1L, GanchosPorta.vchmRemoveFora(), "(vchm) remove sem 'descarregando' conta como fora do caminho 4");
        GanchosPorta.descarregando(w, 12, 12);
        GanchosPorta.vchmRemove(w, 12, 12);
        GanchosPorta.fora(w, 12, 12);
        v.igual(1L, GanchosPorta.vchmRemoveFora(), "(vchm) remove dentro do caminho 4 ('descarregando' registrado) nao conta");
        v.sim(String.join("\n", GanchosPorta.info().estado()).contains("registro 0, fila 0"), "(caminho 4) 'fora' tirou a entrada");

        // S9 mundo que descarrega: a lista nao so cresce
        int conhecidos = GanchosPorta.mundosConhecidos();
        for (int i = 0; i < 300; i++) {
            Mundo m = new Mundo(100 + i, "d" + i, false);
            Ticket x = GanchosPorta.entradaCps(m, 1, 1, true, null);
            GanchosPorta.saida(x);
            GanchosPorta.mundoDescarregado(m);
        }
        v.igual(conhecidos, GanchosPorta.mundosConhecidos(), "(descarga) 300 mundos criados e descarregados: o mapa de mundos volta ao tamanho de antes");
        int linhasMundo = 0;
        for (String s : GanchosPorta.info().estado()) {
            if (s.startsWith("  mundo ")) {
                linhasMundo++;
            }
        }
        v.igual(1, linhasMundo, "(descarga) a lista do nucleo so tem o mundo vivo (a lista nao cresce)");

        // S10 erro do nosso codigo nao chega ao jogo
        Mundo ruim = new Mundo(7, "ruim", true);
        long errosAntes = GanchosPorta.errosDeGancho();
        hoshiestar.ponte21.Ticket tErro = GanchosPorta.entradaCps(ruim, 1, 1, true, null);
        v.sim(tErro != null && GanchosPorta.releia(tErro) && tErro.acao == hoshiestar.ponte21.Ticket.EXECUTAR && tErro.bilhete == null,
                "(erro) o jogo falso lancou: o gancho nao lanca e devolve bilhete EXECUTAR com releia (I14 pelo caminho de erro)");
        v.sim(GanchosPorta.errosDeGancho() == errosAntes + 1, "(erro) o erro nosso foi contado");
        GanchosPorta.vaiPublicar(ruim, 1, 1, false);
        GanchosPorta.pronto(ruim, 1, 1);

        // S11 modo forte pedido: neste passo so existe contar; mundo fora de porta.mundos: nada
        File yml = new File(base, "forte.yml");
        Files.write(yml.toPath(), "porta:\n  ligado: true\n  modo: principal\n  mundos: 'world,5'\n".getBytes(UTF8));
        ParametrosPorta pf = ParametrosPorta.ler(HoshiestarConfig.carregar(yml));
        java.util.Map<String, String> ver = Collections.singletonMap("injecao", "veredito");
        Recusas.Resultado rf = Recusas.avaliar(pf, ver, Collections.<String>emptyList(), Collections.<String, java.util.Set<String>>emptyMap(), Collections.<String, String>emptyMap());
        v.sim(rf.motivosModoForte.isEmpty(), "(forte) com veredito a recusa do boot libera o modo: " + rf.motivosModoForte);
        Porta.configurar(pf, rf.comNaoLiga(null));
        Mundo wf = new Mundo(1, "world", false); // fica em 'principal' no config, mas o passo 5 so tem contar
        Ticket tf = GanchosPorta.entradaCps(wf, 1, 1, true, null);
        v.sim(tf != null, "(forte) mundo coberto ('world'): a porta o cria");
        String estadoForte = String.join("\n", GanchosPorta.info().estado());
        v.sim(estadoForte.contains("mundo 1:world: modo contar"), "(forte) o modo principal pedido vira contar neste passo: " + estadoForte);
        GanchosPorta.saida(tf);
        Mundo fora = new Mundo(2, "outro", false);
        v.sim(GanchosPorta.entradaCps(fora, 1, 1, true, null) == null, "(mundos) mundo fora de porta.mundos: nenhum gancho faz nada");

        // S12 o texto do comando
        ParametrosPorta p = Porta.parametros();
        Ticket tq = GanchosPorta.entradaCps(wf, 0, 0, true, null);
        String quem = String.join("\n", ComandoPorta.executar(new String[] {"quem", "0", "0"}, new int[] {1}, new String[] {"world"}, p, Porta.recusas(), null, GanchosPorta.info()));
        v.sim(quem.contains("porta quem (0, 0):") && quem.contains("PEDIDO") && quem.contains("dono="), "('porta quem 0 0') mostra o pedido em andamento: " + quem);
        GanchosPorta.saida(tq);
        String quemVazio = String.join("\n", ComandoPorta.executar(new String[] {"quem", "0", "0"}, new int[] {1}, new String[] {"world"}, p, Porta.recusas(), null, GanchosPorta.info()));
        v.sim(quemVazio.contains("nenhuma thread esta carregando"), "('porta quem 0 0') sem pedido responde isso: " + quemVazio);
        String semInfo = String.join("\n", ComandoPorta.executar(new String[] {"quem", "0", "0"}, null, null, p, Porta.recusas(), null));
        v.sim(semInfo.contains("sem porta ativa"), "('porta quem 0 0') sem porta ativa responde: " + semInfo);
        String pil = String.join("\n", ComandoPorta.executar(new String[] {"pilhas", "1"}, null, null, p, Porta.recusas(), null, GanchosPorta.info()));
        v.sim(pil.contains("porta pilhas (ate 1 por tipo e mundo)"), "('porta pilhas'): " + pil);
        String estado = String.join("\n", ComandoPorta.executar(new String[] {"estado"}, new int[] {1}, new String[] {"world"}, p, Porta.recusas(), null, GanchosPorta.info()));
        v.sim(estado.contains("contadores:") && estado.contains("ganchos (bytecode 52): fachada ativa"), "('porta estado') traz os contadores por mundo: " + estado.substring(Math.max(0, estado.length() - 400)));
        String uso = String.join("\n", ComandoPorta.executar(new String[] {"quem", "x", "y"}, null, null, p, Porta.recusas(), null));
        v.sim(uso.contains("numero invalido"), "('porta quem x y') numero invalido nao derruba o comando: " + uso);
    }
}
