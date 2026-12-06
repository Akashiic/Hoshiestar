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
package hoshiestar.orcamento;

import hoshiestar.paralelo.Classificador;
import hoshiestar.regioes.FotoMundo;
import hoshiestar.regioes.Mapa;
import hoshiestar.regioes.RaiosPorMundo;
import hoshiestar.regioes.Regionizador;
import hoshiestar.teste.Verifica;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Degrau C, passo 3: o raio de juncao por mundo no interior do Regionizador e na suspensao por secao desconhecida do Nucleo,
 * e a guarda G2 do Classificador REAL (sem muda-lo) vendo essa suspensao. Cada limite e testado dos dois lados (raio 1, 3, 4 e
 * "mundo"): um teste que so olhasse a distancia 1 passaria com a constante antiga.
 */
public final class TesteRaioPorMundo {

    static final class TempoFalso implements Tempo {
        long ns = 5_000_000_000_000L;

        @Override
        public long nano() {
            long r = ns;
            ns += 1000;
            return r;
        }

        @Override
        public long milis() {
            return ns / 1_000_000L;
        }
    }

    static final class JogoFalso implements Jogo {
        FotoMundo[] foto = new FotoMundo[0];
        final List<String> logs = new ArrayList<String>();

        @Override
        public FotoMundo[] fotografar() {
            return foto;
        }

        @Override
        public int[][] spawns() {
            return new int[0][];
        }

        @Override
        public int[][] jogadores() {
            return new int[0][];
        }

        @Override
        public String modDaClasse(String c) {
            return null;
        }

        @Override
        public File pastaDeSaida() {
            return null;
        }

        @Override
        public void log(String l) {
            logs.add(l);
        }

        @Override
        public void avisarOperadores(String l) {
        }
    }

    /** Secoes (sx, sz) do mundo: um chunk no meio de cada uma (chunk sx*16+1, sz*16+1). */
    static FotoMundo mundo(int dim, String nome, int[]... secoes) {
        FotoMundo f = new FotoMundo(dim);
        f.nome = nome;
        for (int[] s : secoes) {
            f.chunk(s[0] * 16 + 1, s[1] * 16 + 1);
        }
        return f;
    }

    static int[] s(int x, int z) {
        return new int[] {x, z};
    }

    static Mapa mapa(Regionizador r, int[] juntas, FotoMundo... m) {
        return r.calcular(m, juntas);
    }

    static Regionizador reg(String lista) {
        return new Regionizador(RaiosPorMundo.ler(lista));
    }

    /** Duas secoes (0,0) e (d,0) do mundo 0: quantas regioes? */
    static int regioes(String lista, int d) {
        return mapa(reg(lista), null, mundo(0, null, s(0, 0), s(d, 0))).nRegioes;
    }

    public static void main(String[] args) throws Exception {
        Verifica v = new Verifica("TesteRaioPorMundo");
        try {
            mapaPorRaio(v);
            doisMundos(v);
            nomes(v);
            recusadosFicamEm3(v);
            igualAoAntigo(v);
            suspensao(v);
            suspensaoDoisMundos(v);
            mundoInteiro(v);
            tetoDoRaio(v);
            g2(v);
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }

    static void mapaPorRaio(Verifica v) {
        // raio 1: a distancia 1 junta, a 2 nao; raio 3: a 3 junta, a 4 nao; raio 4: a 4 junta, a 5 nao
        v.igual(1, regioes("0:1", 1), "(mapa) raio 1: distancia 1 junta");
        v.igual(2, regioes("0:1", 2), "(mapa) raio 1: distancia 2 NAO junta (a constante antiga juntaria)");
        v.igual(1, regioes("0:3", 3), "(mapa) raio 3: distancia 3 junta");
        v.igual(2, regioes("0:3", 4), "(mapa) raio 3: distancia 4 nao junta");
        v.igual(1, regioes("0:4", 4), "(mapa) raio 4: distancia 4 junta (a constante antiga nao juntaria)");
        v.igual(2, regioes("0:4", 5), "(mapa) raio 4: distancia 5 nao junta");
        v.igual(1, regioes("", 3), "(mapa) sem lista: raio 3, distancia 3 junta");
        v.igual(2, regioes("", 4), "(mapa) sem lista: distancia 4 nao junta");
        // diagonal (Chebyshev): (0,0) e (4,4) com raio 4 juntam; (0,0) e (5,4) nao
        v.igual(1, mapa(reg("0:4"), null, mundo(0, null, s(0, 0), s(4, 4))).nRegioes, "(mapa) raio 4: diagonal (4,4) junta");
        v.igual(2, mapa(reg("0:4"), null, mundo(0, null, s(0, 0), s(5, 4))).nRegioes, "(mapa) raio 4: (5,4) nao junta");
        // cadeia: raio 1, secoes 0,1,2,3 juntam transitivamente; 0,1,3 nao (o 3 fica fora)
        v.igual(1, mapa(reg("0:1"), null, mundo(0, null, s(0, 0), s(1, 0), s(2, 0), s(3, 0))).nRegioes, "(mapa) raio 1: cadeia transitiva");
        v.igual(2, mapa(reg("0:1"), null, mundo(0, null, s(0, 0), s(1, 0), s(3, 0))).nRegioes, "(mapa) raio 1: buraco de uma secao separa");
        Mapa m = mapa(reg("0:4,7:1"), null, mundo(0, null, s(0, 0)), mundo(7, null, s(0, 0)));
        int i0 = m.indiceDaDim(0), i7 = m.indiceDaDim(7);
        v.igual(4, m.raioDoIndice(i0), "(mapa) o mapa guarda o raio da dimensao 0");
        v.igual(1, m.raioDoIndice(i7), "(mapa) o mapa guarda o raio da dimensao 7");
        v.sim(!m.mundoInteiroNoIndice(i0), "(mapa) dimensao 0 nao e mundo inteiro");
    }

    static void doisMundos(Verifica v) {
        // no MESMO calculo: dim 0 com raio 1 (distancia 2 separa) e dim 1 com raio 4 (distancia 4 junta), dim 2 no padrao
        Mapa m = mapa(reg("0:1,1:4"), null,
                mundo(0, null, s(0, 0), s(2, 0)), mundo(1, null, s(0, 0), s(4, 0)), mundo(2, null, s(0, 0), s(3, 0), s(7, 0)));
        v.igual(2, m.regiaoNoBloco(0, 20, 20) == m.regiaoNoBloco(0, 2 * 256 + 20, 20) ? 1 : 2, "(dois mundos) dim 0, raio 1: duas regioes");
        v.sim(m.regiaoNoBloco(1, 20, 20) == m.regiaoNoBloco(1, 4 * 256 + 20, 20), "(dois mundos) dim 1, raio 4: uma regiao");
        v.sim(m.regiaoNoBloco(2, 20, 20) == m.regiaoNoBloco(2, 3 * 256 + 20, 20), "(dois mundos) dim 2, padrao 3: 0 e 3 juntam");
        v.sim(m.regiaoNoBloco(2, 3 * 256 + 20, 20) != m.regiaoNoBloco(2, 7 * 256 + 20, 20), "(dois mundos) dim 2: 3 e 7 (distancia 4) nao juntam");
        v.igual(5, m.nRegioes, "(dois mundos) total: 2 + 1 + 2 regioes");
        // secoes de mundos diferentes nunca juntam, qualquer raio
        v.igual(2, mapa(reg("0:4,1:4"), null, mundo(0, null, s(0, 0)), mundo(1, null, s(0, 0))).nRegioes, "(dois mundos) mundos diferentes nunca juntam");
    }

    static void nomes(Verifica v) {
        // nome resolvido quando o mundo carrega: antes (sem o mundo) padrao 3; depois, o raio do nome
        RaiosPorMundo r = RaiosPorMundo.ler("Survival:1, naoexiste:2, 9:4");
        v.igual(3, r.raioDaDim(5), "(nomes) antes de o mundo carregar: padrao 3");
        v.igual(4, r.raioDaDim(9), "(nomes) item por numero vale logo");
        v.igual(2, r.naoResolvidos().size(), "(nomes) dois nomes sem mundo ainda");
        Regionizador g = new Regionizador(r);
        Mapa m1 = g.calcular(new FotoMundo[] {mundo(5, "world", s(0, 0), s(2, 0))}, null);
        v.igual(1, m1.nRegioes, "(nomes) mundo 'world' nao e nome da lista: raio 3 junta distancia 2");
        Mapa m2 = g.calcular(new FotoMundo[] {mundo(5, "survival", s(0, 0), s(2, 0))}, null);
        v.igual(2, m2.nRegioes, "(nomes) mundo 'survival' carregou: nome sem diferenca de caixa, raio 1 separa distancia 2");
        v.igual(1, g.raioDaDim(5), "(nomes) raioDaDim(5) = 1");
        v.igual(1, r.naoResolvidos().size(), "(nomes) so 'naoexiste' fica sem mundo (so aviso)");
        v.igual("naoexiste", r.naoResolvidos().get(0), "(nomes) o que sobrou e o nome inexistente");
        v.sim(r.recusas().isEmpty(), "(nomes) nome inexistente NAO e recusa");
        // numero vence nome na mesma dimensao
        RaiosPorMundo r2 = RaiosPorMundo.ler("survival:1,5:4");
        new Regionizador(r2).calcular(new FotoMundo[] {mundo(5, "survival", s(0, 0))}, null);
        v.igual(4, r2.raioDaDim(5), "(nomes) numero vence nome na mesma dimensao");
        // um nome que casa com varias dimensoes vale para todas
        RaiosPorMundo r3 = RaiosPorMundo.ler("igual:2");
        new Regionizador(r3).calcular(new FotoMundo[] {mundo(3, "igual", s(0, 0)), mundo(4, "IGUAL", s(0, 0))}, null);
        v.sim(r3.raioDaDim(3) == 2 && r3.raioDaDim(4) == 2, "(nomes) nome que casa com duas dimensoes vale para as duas");
        // dimensao nova aparece em foto posterior com nome ja ligado: tambem recebe o raio do nome
        RaiosPorMundo r4 = RaiosPorMundo.ler("igual:7");
        r4.observar(new FotoMundo[] {mundo(3, "igual", s(0, 0))});
        r4.observar(new FotoMundo[] {mundo(3, "igual", s(0, 0)), mundo(4, "igual", s(0, 0))});
        v.sim(r4.raioDaDim(3) == 7 && r4.raioDaDim(4) == 7, "(nomes) dimensao nova em foto posterior com nome ja ligado recebe o raio");
    }

    static void recusadosFicamEm3(Verifica v) {
        RaiosPorMundo r = RaiosPorMundo.ler("0:0, 1:-2, 2:abc, 3:, 4, 5:2");
        v.igual(5, r.recusas().size(), "(recusa) cinco recusas: 0, -2, abc, vazio e sem valor");
        v.sim(r.recusas().get(0).contains("menor que 1"), "(recusa) o motivo diz 'menor que 1': " + r.recusas().get(0));
        v.igual(3, r.raioDaDim(0), "(recusa) raio 0 recusado: o mundo fica em 3");
        v.igual(3, r.raioDaDim(1), "(recusa) raio -2 recusado: fica em 3");
        v.igual(2, r.raioDaDim(5), "(recusa) o item bom da mesma lista vale");
        v.igual(2, regioes("0:0", 4), "(recusa) com raio 0 recusado, distancia 4 nao junta (raio 3)");
        v.igual(1, regioes("0:0", 3), "(recusa) com raio 0 recusado, distancia 3 junta (raio 3)");
    }

    static void tetoDoRaio(Verifica v) {
        RaiosPorMundo r = RaiosPorMundo.ler("0:16, 1:17, 2:100000, 3:2147483647, 4:99999999999");
        v.igual(4, r.recusas().size(), "(teto) 17, 100000, 2147483647 recusados por teto e 99999999999 por nao caber em int: " + r.recusas());
        v.sim(r.recusas().size() >= 3 && r.recusas().get(0).contains("maior que"), "(teto) o motivo diz 'maior que'");
        v.igual(16, r.raioDaDim(0), "(teto) 16 (o maximo) vale");
        v.igual(3, r.raioDaDim(1), "(teto) 17 recusado: fica em 3");
        v.igual(3, r.raioDaDim(3), "(teto) 2147483647 recusado: fica em 3");
        // nome e numero na mesma dimensao: sem aviso falso de "nenhum mundo se chama world"
        RaiosPorMundo q = RaiosPorMundo.ler("0:4,world:2");
        new Regionizador(q).calcular(new FotoMundo[] {mundo(0, "world", s(0, 0))}, null);
        v.igual(0, q.naoResolvidos().size(), "(nomes) 'world' casou com a dim 0 (ja dada por numero): sem aviso falso");
        v.igual(4, q.raioDaDim(0), "(nomes) o numero vence o nome na mesma dimensao");
    }

    static void igualAoAntigo(Verifica v) {
        // diferencial: Regionizador() / Regionizador(vazio) / Regionizador(3) dao a mesma particao em fotos aleatorias
        Random rnd = new Random(42);
        int dif = 0;
        for (int t = 0; t < 300; t++) {
            FotoMundo a = mundo(0, null), b = mundo(-1, null);
            for (int i = 0; i < 25; i++) {
                a.chunk(rnd.nextInt(400) - 200, rnd.nextInt(400) - 200);
                b.chunk(rnd.nextInt(200) - 100, rnd.nextInt(200) - 100);
            }
            Mapa x = new Regionizador().calcular(new FotoMundo[] {a, b}, new int[] {5});
            Mapa y = new Regionizador(RaiosPorMundo.semItens()).calcular(new FotoMundo[] {a, b}, new int[] {5});
            Mapa z = new Regionizador(3).calcular(new FotoMundo[] {a, b}, new int[] {5});
            if (!igual(x, y) || !igual(x, z)) {
                dif++;
            }
        }
        v.igual(0, dif, "(igual) sem lista, a particao e a de antes em 300 fotos aleatorias");
    }

    static boolean igual(Mapa x, Mapa y) {
        if (x.nRegioes != y.nRegioes) {
            return false;
        }
        for (int d : new int[] {0, -1}) {
            for (int cx = -200; cx <= 200; cx += 3) {
                for (int cz = -200; cz <= 200; cz += 3) {
                    if (x.regiaoNoChunk(d, cx, cz) != y.regiaoNoChunk(d, cx, cz)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Nucleo com a secao (0,0) conhecida em cada mundo dado e a lista de raios; devolve o nucleo no meio do tick 1. */
    static Nucleo nucleo(String lista, JogoFalso j, FotoMundo... mundos) {
        return nucleo(lista, "", j, mundos);
    }

    static Nucleo nucleo(String lista, String sempreJunto, JogoFalso j, FotoMundo... mundos) {
        List<String> av = new ArrayList<String>();
        Parametros p = Parametros.ler(45, 10, 40, 4, 40, 100, true, "", "", "", sempreJunto, true, 25, 5, true, lista, av);
        j.foto = mundos;
        Nucleo n = new Nucleo(p, j, new TempoFalso(), false, false);
        n.inicioTick();
        return n;
    }

    /** Pede um tile na secao (sx, 0) da dimensao: a secao e desconhecida. */
    static void tileEm(Nucleo n, int dim, int sx) {
        n.tile(dim, sx * 256 + 20, 20);
    }

    static void suspensao(Verifica v) {
        // raio R: a secao desconhecida a distancia R suspende a regiao conhecida; a R + 1 nao
        for (int R : new int[] {1, 3, 4}) {
            Nucleo dentro = nucleo("0:" + R, new JogoFalso(), mundo(0, null, s(0, 0)));
            v.igual(1, dentro.mapa().nRegioes, "(suspensao R=" + R + ") uma regiao no mapa");
            v.sim(dentro.regiaoLivre(0), "(suspensao R=" + R + ") antes: regiao livre");
            tileEm(dentro, 0, R);
            v.igual(1, dentro.desconhecidasVistas(), "(suspensao R=" + R + ") uma secao desconhecida vista");
            v.sim(!dentro.regiaoLivre(0), "(suspensao R=" + R + ") secao desconhecida a distancia " + R + " SUSPENDE a regiao");
            Nucleo fora = nucleo("0:" + R, new JogoFalso(), mundo(0, null, s(0, 0)));
            tileEm(fora, 0, R + 1);
            v.igual(1, fora.desconhecidasVistas(), "(suspensao R=" + R + ") a secao a " + (R + 1) + " tambem e vista como desconhecida");
            v.sim(fora.regiaoLivre(0), "(suspensao R=" + R + ") mas a distancia " + (R + 1) + " NAO suspende");
        }
        // sem lista: raio 3 como sempre
        Nucleo a = nucleo("", new JogoFalso(), mundo(0, null, s(0, 0)));
        tileEm(a, 0, 3);
        v.sim(!a.regiaoLivre(0), "(suspensao) sem lista: distancia 3 suspende");
        Nucleo b = nucleo("", new JogoFalso(), mundo(0, null, s(0, 0)));
        tileEm(b, 0, 4);
        v.sim(b.regiaoLivre(0), "(suspensao) sem lista: distancia 4 nao suspende");
        // por nome: o nome ja foi resolvido no calculo que fez o mapa
        Nucleo c = nucleo("survival:1", new JogoFalso(), mundo(0, "survival", s(0, 0)));
        tileEm(c, 0, 2);
        v.sim(c.regiaoLivre(0), "(suspensao) mundo por nome com raio 1: distancia 2 nao suspende");
        Nucleo d = nucleo("survival:1", new JogoFalso(), mundo(0, "survival", s(0, 0)));
        tileEm(d, 0, 1);
        v.sim(!d.regiaoLivre(0), "(suspensao) mundo por nome com raio 1: distancia 1 suspende");
    }

    static void suspensaoDoisMundos(Verifica v) {
        // dois mundos no mesmo Nucleo: dim 0 raio 1, dim 1 raio 4
        for (int caso = 0; caso < 4; caso++) {
            Nucleo n = nucleo("0:1,1:4", new JogoFalso(), mundo(0, null, s(0, 0)), mundo(1, null, s(0, 0)));
            int r0 = n.mapa().regiaoNoBloco(0, 20, 20), r1 = n.mapa().regiaoNoBloco(1, 20, 20);
            v.sim(r0 >= 0 && r1 >= 0 && r0 != r1, "(dois mundos) cada mundo tem a sua regiao");
            int dim = caso < 2 ? 0 : 1;
            int sx = caso == 0 ? 2 : caso == 1 ? 1 : caso == 2 ? 4 : 5;
            boolean esperaSuspensa = caso == 1 || caso == 2;
            tileEm(n, dim, sx);
            int alvo = dim == 0 ? r0 : r1, outro = dim == 0 ? r1 : r0;
            v.igual(!esperaSuspensa, n.regiaoLivre(alvo), "(dois mundos) dim " + dim + " secao desconhecida a " + sx + ": suspensa=" + esperaSuspensa);
            v.sim(n.regiaoLivre(outro), "(dois mundos) a regiao do outro mundo nunca e suspensa");
        }
    }

    static void mundoInteiro(Verifica v) {
        // "mundo": a dimensao inteira e uma regiao, mesmo com secoes a 50 de distancia; reusa a lista do sempre-junto
        Mapa m = mapa(reg("0:mundo"), null, mundo(0, null, s(0, 0), s(50, 0), s(-30, 40)), mundo(1, null, s(0, 0), s(50, 0)));
        v.igual(3, m.nRegioes, "(mundo) dim 0 inteira = 1 regiao; dim 1 (raio 3): 2 regioes");
        v.sim(m.mundoInteiroNoIndice(m.indiceDaDim(0)) && !m.mundoInteiroNoIndice(m.indiceDaDim(1)), "(mundo) so a dim 0 e mundo inteiro");
        // junto com orcamento.sempre_junto_dimensoes (a mesma lista de dimensoes): 1 vira inteira pela lista antiga
        Mapa m2 = mapa(reg("0:mundo"), new int[] {1}, mundo(0, null, s(0, 0), s(50, 0)), mundo(1, null, s(0, 0), s(50, 0)));
        v.igual(2, m2.nRegioes, "(mundo) as duas listas somam: dim 0 por 'mundo' e dim 1 pelo sempre_junto");
        // por nome
        RaiosPorMundo r = RaiosPorMundo.ler("skyblock:mundo");
        Mapa m3 = new Regionizador(r).calcular(new FotoMundo[] {mundo(8, "SkyBlock", s(0, 0), s(40, 0))}, null);
        v.igual(1, m3.nRegioes, "(mundo) por nome: o mundo 'SkyBlock' vira uma regiao so");
        v.sim(r.mundoInteiro(8), "(mundo) a tabela diz mundo inteiro na dimensao 8");
        // suspensao: secao desconhecida longe, no mundo inteiro, suspende a regiao do mundo
        // dimensao 5 (indice interno 0) e dimensao 0 (indice interno 1): pega troca entre indice e numero
        Nucleo n = nucleo("5:mundo", new JogoFalso(), mundo(5, null, s(0, 0), s(40, 0)), mundo(0, null, s(0, 0)));
        int r0 = n.mapa().regiaoNoBloco(5, 20, 20), r1 = n.mapa().regiaoNoBloco(0, 20, 20);
        tileEm(n, 5, 100);
        v.sim(!n.regiaoLivre(r0), "(mundo) secao desconhecida a 100 secoes suspende a regiao do mundo inteiro");
        v.sim(n.regiaoLivre(r1), "(mundo) a regiao do outro mundo segue livre");
        // sempre_junto_dimensoes (chave antiga) sem lista de raios: o comportamento de antes (so perto suspende)
        Nucleo sj = nucleo("", "0", new JogoFalso(), mundo(0, null, s(0, 0), s(40, 0)));
        int rs = sj.mapa().regiaoNoBloco(0, 20, 20);
        tileEm(sj, 0, 10);
        v.sim(sj.regiaoLivre(rs), "(sempre_junto) secao desconhecida a 10 secoes NAO suspende (igual ao jar anterior)");
        Nucleo sj2 = nucleo("", "0", new JogoFalso(), mundo(0, null, s(0, 0), s(40, 0)));
        tileEm(sj2, 0, 2);
        v.sim(!sj2.regiaoLivre(sj2.mapa().regiaoNoBloco(0, 20, 20)), "(sempre_junto) secao desconhecida a 2 secoes suspende");
    }

    /** O Classificador REAL com uma Visao que pergunta ao Nucleo real (regiaoLivre) e ao mapa dele. */
    static final class VisaoDoNucleo implements Classificador.Visao {
        final Nucleo n;
        final Set<Long> carregados = new HashSet<Long>();

        VisaoDoNucleo(Nucleo n) {
            this.n = n;
            for (int cx = 0; cx <= 2; cx++) {
                for (int cz = 0; cz <= 2; cz++) {
                    carregados.add(((long) cx << 32) ^ (cz & 0xffffffffL));
                }
            }
        }

        @Override
        public int tamanho() {
            return 1;
        }

        @Override
        public Object tile(int i) {
            return this;
        }

        @Override
        public boolean valido(int i) {
            return true;
        }

        @Override
        public int tipo(int i) {
            return Classificador.MESA;
        }

        @Override
        public String classe(int i) {
            return "net.minecraft.tileentity.TileEntityEnchantmentTable";
        }

        @Override
        public int x(int i) {
            return 24;
        }

        @Override
        public int y(int i) {
            return 64;
        }

        @Override
        public int z(int i) {
            return 24;
        }

        @Override
        public boolean fechado(int i) {
            return true;
        }

        @Override
        public boolean vizinhosComTile(int i) {
            return true;
        }

        @Override
        public boolean firewallDeixa(int i) {
            return true;
        }

        @Override
        public boolean chunkCarregado(int cx, int cz) {
            return carregados.contains(((long) cx << 32) ^ (cz & 0xffffffffL));
        }

        @Override
        public int regiaoDoChunk(int cx, int cz) {
            return n.mapa().regiaoNoChunk(0, cx, cz);
        }

        @Override
        public int nRegioes() {
            return n.mapa().nRegioes;
        }

        @Override
        public boolean regiaoLivre(int r) {
            return n.regiaoLivre(r);
        }
    }

    static int motivo(Nucleo n) {
        Classificador c = new Classificador();
        c.classificar(new VisaoDoNucleo(n), new boolean[] {false, true, true, true}, null);
        return c.motivo(0);
    }

    static void g2(Verifica v) {
        // a mesa fica na secao 0 do mundo 0 (chunks 0 a 2 carregados). Secao desconhecida a distancia R: G2; a R + 1: elegivel.
        for (int R : new int[] {1, 3, 4}) {
            Nucleo a = nucleo("0:" + R, new JogoFalso(), mundo(0, null, s(0, 0)));
            v.igual(Classificador.ELEGIVEL, motivo(a), "(G2 R=" + R + ") sem secao desconhecida: elegivel");
            tileEm(a, 0, R);
            v.igual(Classificador.G2_CORTE, motivo(a), "(G2 R=" + R + ") secao desconhecida a " + R + ": o Classificador do B ve G2");
            Nucleo b = nucleo("0:" + R, new JogoFalso(), mundo(0, null, s(0, 0)));
            tileEm(b, 0, R + 1);
            v.igual(Classificador.ELEGIVEL, motivo(b), "(G2 R=" + R + ") secao desconhecida a " + (R + 1) + ": continua elegivel");
        }
        Nucleo m = nucleo("0:mundo", new JogoFalso(), mundo(0, null, s(0, 0), s(40, 0)));
        // a mesa esta no chunk (1,1), da secao 0, que no mundo inteiro e da mesma (unica) regiao
        tileEm(m, 0, 90);
        v.igual(Classificador.G2_CORTE, motivo(m), "(G2 mundo) secao desconhecida longe, no mundo inteiro: G2");
    }
}
