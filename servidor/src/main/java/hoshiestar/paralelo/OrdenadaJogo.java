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

import hoshiestar.api.Log;
import hoshiestar.regioes.MapaSecoes;
import net.minecraft.crash.CrashReport;
import net.minecraft.crash.CrashReportCategory;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.ReportedException;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * O modo {@code sombra_ordenada} no jogo (plano do Degrau B, passo 4). So entra aqui quem {@link GanchosParalelo} manda,
 * e so com {@link GanchosParalelo#ordenada} verdadeiro.
 *
 * <ul>
 * <li><b>Despacho</b> ({@link #despachar}, no laco, uma linha antes do gancho do orcamento): pergunta ao firewall, em
 * serie, se o tile pode ticar ({@code WorldMutationGuard.allowTileEntityTick}, a mesma pergunta da chamada que o firewall
 * pos no laco); "nao" = o tile nao tica, como no original. "Sim" = o tile entra no lote da regiao, na ordem do laco, e o
 * laco segue ({@code continue}).</li>
 * <li><b>Fase</b> ({@link #fimDoLaco}, depois do laco): (teste) {@code injetar quebrar}; os lotes que uma escrita em serie
 * sujou; fecha a vez do orcamento (secao 7: o tempo dos lotes nao cai na conta da ultima regiao em serie); foto dos
 * invariantes; a thread do servidor roda os lotes sozinha ({@link Ordenada}), com o contexto "lote R" aberto (as guardas
 * contam e os pontos "A" vao para o lote); confere os invariantes; {@link Juncao}; a politica da secao 9.</li>
 * </ul>
 *
 * <p>Erro no nosso codigo no meio de um tick: os tiles ja despachados rodam em serie, uma vez (a {@link Juncao#emergencia}
 * anda pelos cursores do lote), e os que ainda nao foram despachados ficam no laco original. Nunca um tile despachado
 * fica sem ticar por erro nosso.
 *
 * <p>So a thread do servidor.
 */
final class OrdenadaJogo {

    private OrdenadaJogo() {
    }

    static final ArrayList<Lote> LOTES = new ArrayList<Lote>();
    private static Lote[] porRegiao = new Lote[0];
    private static int dimIdx = -1;
    /** Erro nosso neste tick: nenhum despacho novo; os lotes rodam em serie no fim do laco. */
    static boolean falhouNoTick;
    /**
     * Passo 6: neste tick quem roda os lotes sao as threads de regiao (modo {@code paralelo} com a fase aberta). Escrito so
     * por {@code GanchosParalelo.abrir}, na thread do servidor.
     */
    static boolean paralela;
    /** {@code rebaixar} (secao 9): a dimensao fica em serie ate o proximo boot. */
    static volatile String rebaixado;
    private static final Invariantes.Foto FASE_ANTES = new Invariantes.Foto();
    private static final Invariantes.Foto FASE_DEPOIS = new Invariantes.Foto();
    private static int falhasLogadas;

    // ---- comeco do tick e despacho

    /** {@code abrir}: lotes vazios para as regioes deste tick. Lotes que sobraram (fase esquecida) sao descartados antes. */
    static void novoTick(int nRegioes, int di) {
        if (!LOTES.isEmpty()) {
            descartar();
        }
        if (porRegiao.length < nRegioes) {
            porRegiao = new Lote[Math.max(nRegioes, porRegiao.length * 2)];
        } else {
            java.util.Arrays.fill(porRegiao, null);
        }
        dimIdx = di;
        falhouNoTick = false;
    }

    /**
     * Fase esquecida em MONTANDO (um tile em serie lancou depois do despacho e o laco saiu sem {@code fimLaco}): os tiles
     * dos lotes nao ticam neste tick, como os tiles depois do erro no original (plano, secao 2).
     */
    static void descartar() {
        int n = 0;
        for (Lote l : LOTES) {
            n += l.tamanho() - Math.min(l.proximo, l.tamanho());
        }
        GanchosParalelo.PAINEL.lotesDescartados += LOTES.size();
        if (GanchosParalelo.PAINEL.lotesDescartados <= 5 * Math.max(1, LOTES.size())) {
            Log.aviso("paralelo (sombra_ordenada): " + LOTES.size() + " lote(s) de uma fase esquecida descartado(s) (" + n
                    + " tile(s) nao ticaram naquele tick; o laco saiu por excecao de um tile em serie, como no original)");
        }
        LOTES.clear();
        java.util.Arrays.fill(porRegiao, null);
    }

    static boolean temLotes() {
        return !LOTES.isEmpty();
    }

    /**
     * Despacho de um tile de regiao elegivel e classe liberada (ja conferido por quem chama). Devolve verdadeiro se o laco
     * deve seguir sem ticar o tile aqui (foi para o lote, ou o firewall disse "nao"). Erro sobe (quem chama trata como erro
     * nosso e o tile tica pela chamada original).
     */
    static boolean despachar(World w, TileEntity te, int r) throws Exception {
        if (falhouNoTick || r < 0 || r >= porRegiao.length) {
            return false;
        }
        Method fw = Firewall.metodo();
        if (fw != null && !Boolean.TRUE.equals(fw.invoke(null, te, w))) {
            GanchosParalelo.PAINEL.barradosNoDespacho++;
            return true; // o firewall nao deixa ticar: o original tambem nao ticaria (runTileEntityUpdate)
        }
        Lote l = porRegiao[r];
        if (l == null) {
            l = new Lote(r, paralela ? ParaleloJogo.TICADOR : TICADOR);
            porRegiao[r] = l;
            LOTES.add(l);
        }
        l.adicionar(te, MapaSecoes.chave(dimIdx, te.xCoord >> 8, te.zCoord >> 8));
        return true;
    }

    // ---- fim do laco: a fase e a juncao

    /**
     * O que o fim do laco apurou, guardado em campos simples ANTES de qualquer texto ou log (revisao 2 do passo 4, n1): a
     * decisao "parar" sai destes campos, e nada que venha depois (um {@code toString} de terceiros que lanca, o log, o
     * crash-report) pode desfaze-la.
     */
    static final class Cauda {
        Juncao.Resultado res;
        /** Algum lote fechou com erro de tile ou com a thread morta (lido dos fechos, sem texto). */
        boolean falhaNaFase;
        /** Violacao de guarda na fase (thread do servidor no sombra_ordenada; pedidos delegados no paralelo). */
        boolean violou;
        int violacoes;
        boolean invariante;
        /** Erro interno com lotes publicados e sem saber se ha thread de regiao dentro deles: para sempre, sem rodar nada. */
        Throwable fatal;
        FaseParalela.Resultado fase;
        boolean paralela;

        boolean falha() {
            return falhaNaFase || (res != null && res.temFalha());
        }

        boolean violacao() {
            return violou || invariante;
        }
    }

    /** O que este tick ja apurou (para {@link #pararDeUltimoRecurso}); null fora do fim do laco. */
    private static Cauda daVez;

    /**
     * Roda a fase deste tick. Devolve a excecao que o jogo deve receber ({@code ao_falhar}/{@code ao_violar: parar}: o
     * caminho de crash de hoje) ou null. Nunca lanca (erro nosso vira emergencia), e um erro nosso depois de uma falha ou
     * violacao nunca engole o "parar" ({@link Cauda}).
     */
    static RuntimeException fimDoLaco(World w) {
        if (LOTES.isEmpty() && !paralela) {
            return null;
        }
        Cauda c = new Cauda();
        c.paralela = paralela;
        daVez = c;
        try {
            corpo(w, c);
        } catch (Throwable t) {
            contarErro("erro no nosso codigo no fim do laco", t);
        } finally {
            if (c.paralela) {
                try {
                    ParaleloJogo.fechar(); // JUNCAO (ou MONTANDO) -> FECHADA: sem isto a proxima fase nao abre
                } catch (Throwable t) {
                    contarErro("erro ao fechar a fase paralela", t);
                }
            }
        }
        RuntimeException r = veredito(c);
        daVez = null;
        return r;
    }

    /**
     * Um erro nosso escapou entre o fim da fase e a volta de {@link #fimDoLaco} (nao deveria: ele nao lanca). Se o tick ja
     * tinha falha ou violacao e a politica manda parar, a excecao sai para o jogo assim mesmo.
     */
    static RuntimeException pararDeUltimoRecurso(Throwable erroNosso) {
        Cauda c = daVez;
        daVez = null;
        if (c == null) {
            return null;
        }
        RuntimeException r = veredito(c);
        if (r != null && erroNosso != null) {
            try {
                r.addSuppressed(erroNosso);
            } catch (Throwable t) {
                // nada
            }
        }
        return r;
    }

    private static void contarErro(String texto, Throwable t) {
        try {
            GanchosParalelo.PAINEL.errosNossos++;
            Log.erro("paralelo (" + nomeDoModo() + "): " + texto, t);
        } catch (Throwable t2) {
            // o log nunca derruba a fase
        }
    }

    static String nomeDoModo() {
        return paralela ? "paralelo" : "sombra_ordenada";
    }

    /** Algum lote fechou com erro de tile ou com a thread morta? So le os fechos (nenhum texto, nenhum codigo de terceiros). */
    private static boolean temErroOuMorte(List<Andamento> and) {
        for (Andamento a : and) {
            Andamento.Fecho f = a.fecho();
            if (f == null || f.fim == Andamento.Fim.ERRO || f.fim == Andamento.Fim.MORREU) {
                return true;
            }
        }
        return false;
    }

    private static void corpo(World w, Cauda c) {
        Painel P = GanchosParalelo.PAINEL;
        List<Lote> lotes = new ArrayList<Lote>(LOTES);
        LOTES.clear();
        java.util.Arrays.fill(porRegiao, null);
        final int nRegioes = porRegiao.length;
        long t0 = System.nanoTime();
        int tiles = 0;
        for (Lote l : lotes) {
            tiles += l.tamanho();
        }
        if (!lotes.isEmpty()) {
            P.ticksComLotes++;
        }
        P.lotesTick = lotes.size();
        P.tilesLotesTick = tiles;
        P.lotesTotal += lotes.size();
        P.tilesLotesTotal += tiles;
        Juncao.Resultado res = null;
        Quebra q = null;
        List<Andamento> and = null;
        try {
            if (!falhouNoTick && Congelar.TESTE && !lotes.isEmpty()) {
                q = Quebra.executar(w, lotes);
            }
            int sujos = 0;
            for (Lote l : lotes) {
                if (Registro.sujo(l.regiao)) {
                    l.sujar();
                    sujos++;
                }
            }
            P.lotesSujosFase += sujos;
            if (falhouNoTick) {
                if (hoshiestar.orcamento.Orcamento.LIGADO) {
                    hoshiestar.orcamento.GanchosOrcamento.fimLaco();
                }
                res = emergencia(lotes, "erro no nosso codigo no despacho deste tick");
            } else if (c.paralela) {
                // passo 6: as threads de regiao ticam os lotes; a thread do servidor espera na barreira e atende os pedidos
                ParaleloJogo.preparar(lotes);
                long tl = System.nanoTime();
                FaseParalela.Resultado fr = ParaleloJogo.fase().rodar(lotes, nRegioes);
                P.nsLotesTotal += System.nanoTime() - tl;
                and = fr.andamentos; // daqui em diante todo lote esta FECHADO: nenhuma thread de regiao toca neles
                c.fase = fr;
                c.falhaNaFase = temErroOuMorte(and);
                c.violacoes = fr.pedidos.size();
                c.violou = c.violacoes > 0;
                c.invariante = !fr.invariantes.isEmpty() && !fr.abortada; // Hoshiestar (revisao final do passo 9, m1): fase abortada pela parada nao e violacao
                if (c.invariante) {
                    P.invariantesFase++;
                }
                long tj = System.nanoTime();
                // fase abortada (a parada do servidor veio de outra thread, que ja segue para salvar): nenhum tile roda mais
                res = Juncao.juntar(and, !fr.abortada);
                P.nsJuncaoTotal += System.nanoTime() - tj;
            } else {
                if (hoshiestar.orcamento.Orcamento.LIGADO) {
                    hoshiestar.orcamento.GanchosOrcamento.fimLaco(); // secao 7: fecha a vez da ultima regiao em serie
                }
                GanchosParalelo.foto(w, FASE_ANTES);
                long tl = System.nanoTime();
                try {
                    and = Ordenada.rodar(lotes, CONTEXTO);
                } finally {
                    CONTEXTO.fechar();
                }
                P.nsLotesTotal += System.nanoTime() - tl;
                c.falhaNaFase = temErroOuMorte(and);
                c.violacoes = Registro.violacoesTick;
                c.violou = c.violacoes > 0;
                GanchosParalelo.foto(w, FASE_DEPOIS);
                List<String> dif = Invariantes.comparar(FASE_ANTES, FASE_DEPOIS);
                if (!dif.isEmpty() && Registro.violacoesTick == 0) {
                    c.invariante = true;
                    P.invariantesFase++;
                    if (P.invariantesFase <= 5) {
                        Log.aviso("paralelo (sombra_ordenada): invariante da fase quebrado entre o comeco dos lotes e a barreira: " + dif);
                    }
                }
                Guardas.fase = Guardas.FECHADA; // juncao: em serie, como depois da barreira (o portao nao segura mais)
                long tj = System.nanoTime();
                res = Juncao.juntar(and);
                P.nsJuncaoTotal += System.nanoTime() - tj;
            }
        } catch (Throwable t) {
            contarErro("erro no nosso codigo na fase; os tiles que faltam rodam em serie, uma vez", t);
            Juncao.Resultado e = null;
            if (c.paralela && and != null) {
                // erro nosso DEPOIS da barreira: todos os lotes estao fechados; a juncao anda pelos cursores e so toca lote
                // com fecho, entao chama-la de novo nao repete nada e respeita erro, aborto e morte
                try {
                    Guardas.fase = Guardas.FECHADA;
                    GanchosParalelo.PAINEL.emergencias++;
                    e = Juncao.juntar(and, c.fase == null || !c.fase.abortada);
                } catch (Throwable t2) {
                    c.fatal = t2;
                }
            } else if (c.paralela && ParaleloJogo.fase().publicouSemVoltar()) {
                // erro com os lotes entregues a barreira e sem a fase de volta: pode haver thread de regiao dentro de um
                // lote. Rodar os lotes em serie aqui seria o mesmo tile em duas threads: nada roda, e o servidor para
                c.fatal = t;
            } else {
                // sombra_ordenada, ou paralelo antes de publicar: so esta thread conhece os lotes
                CONTEXTO.fechar();
                e = emergencia(lotes, "erro no nosso codigo na fase");
            }
            if (res == null) {
                res = e;
            } else if (e != null) {
                res.falhas.addAll(e.falhas);
                res.itensEmSerie += e.itensEmSerie;
                res.adiadosAplicados += e.adiadosAplicados;
            }
        }
        c.res = res; // a politica ja tem tudo o que precisa; o resto e contagem e log, e nao pode desfaze-la
        try {
            int pulados = 0;
            for (Lote l : lotes) {
                pulados += l.pulados();
                if (c.paralela && l.nsSerie() > 0L) {
                    ParaleloJogo.JOGO.tempoDoLote(l.regiao, l.nsSerie()); // o resto em serie tambem e custo da regiao
                }
            }
            P.puladosTotal += pulados;
            if (res != null) {
                P.adiadosAplicadosTotal += res.adiadosAplicados;
                P.itensEmSerieTotal += res.itensEmSerie;
                P.lotesEmSerieTotal += res.lotesEmSerie;
                P.falhasTotal += res.falhas.size();
            }
            P.nsFaseTotal += System.nanoTime() - t0;
            if (c.fase != null) {
                registrarFase(c.fase, P);
            }
            if (q != null) {
                q.relatar();
            }
            if (res != null) {
                for (Juncao.Falha f : res.falhas) {
                    if (falhasLogadas++ < 10) {
                        logarFalha(f);
                    }
                }
            }
            hoshiestar.vigia.Marcas.tile(null); // a juncao marcou os tiles em serie; o laco ja tinha acabado
        } catch (Throwable t) {
            contarErro("erro no nosso codigo depois da juncao (contagem e log)", t);
        }
    }

    /** O log de uma falha nunca derruba o fim do laco (a excecao de terceiros pode ter {@code toString} quebrado). */
    private static void logarFalha(Juncao.Falha f) {
        try {
            Log.erro("paralelo (" + nomeDoModo() + "): falha na fase: " + f, f.erro);
        } catch (Throwable t) {
            try {
                Log.erro("paralelo (" + nomeDoModo() + "): falha na fase: " + f + " (a excecao nao pode ser escrita no log: " + t.getClass().getName() + ")", null);
            } catch (Throwable t2) {
                // nada
            }
        }
    }

    private static int violacoesLogadas;

    /** Passo 6: numeros da fase paralela e o registro de cada violacao (pedido delegado), com as duas regioes e a pilha. */
    private static void registrarFase(FaseParalela.Resultado fr, Painel P) {
        P.fasesParalelas++;
        P.violacoesFase += fr.pedidos.size();
        P.nsBarreiraTotal += fr.nsBarreira;
        if (fr.nsBarreira > P.nsBarreiraMax) {
            P.nsBarreiraMax = fr.nsBarreira;
        }
        P.despejosFase += fr.despejos;
        P.mortosFase += fr.mortos;
        if (fr.abortada) {
            P.fasesAbortadas++;
        }
        if (!fr.invariantes.isEmpty() && P.invariantesFase <= 5) {
            Log.aviso("paralelo: invariante da fase quebrado entre a publicacao dos lotes e a barreira, sem pedido delegado que o explique: " + fr.invariantes);
        }
        for (Pedido p : fr.pedidos) {
            if (violacoesLogadas++ >= 20) {
                break;
            }
            StringBuilder b = new StringBuilder("paralelo: VIOLACAO na fase (pedido delegado): ");
            Object o = p.op;
            if (o instanceof FaseParalela.Delegada) {
                FaseParalela.Delegada<?> d = (FaseParalela.Delegada<?>) o;
                b.append(d.op.texto);
                if (d.comPosicao) {
                    b.append(" em (").append(d.x).append(", ").append(d.z).append(')');
                }
                b.append("; regiao do lote ").append(d.regiaoDoLote).append("; regiao alvo ")
                        .append(d.regiaoAlvo >= 0 ? String.valueOf(d.regiaoAlvo) : d.regiaoAlvo == -1 ? "nenhuma (posicao sem regiao)" : "nenhuma (operacao sem posicao ou em outro mundo)");
                b.append("; a operacao rodou na thread '").append(d.rodouEm).append("' (isPrimaryThread() = ").append(d.primaria).append(')');
            }
            b.append("; tile da vez: ").append(p.descricao).append(" (lote ").append(p.chave).append(", item ").append(p.item)
                    .append("); thread de regiao '").append(p.thread).append('\'');
            long[] sujou = p.sujou();
            if (sujou.length > 0) {
                b.append("; lotes que ela sujou (o resto deles roda em serie na juncao): ").append(java.util.Arrays.toString(sujou));
            }
            b.append(". Pilha de quem pediu:");
            for (StackTraceElement el : p.pilha) {
                b.append("\n\tat ").append(el);
            }
            Log.erro(b.toString(), null);
        }
    }

    /**
     * A politica da secao 9, decidida so com os campos da {@link Cauda}. Nunca lanca: se o texto do motivo ou o
     * crash-report nao puderem ser montados, o "parar" sai com uma excecao simples.
     */
    private static RuntimeException veredito(Cauda c) {
        if (c.fatal != null) {
            RuntimeException e = new RuntimeException("paralelo (" + (c.paralela ? "paralelo" : "sombra_ordenada")
                    + "): erro interno com lotes publicados; o servidor para (nenhum lote foi rodado de novo)");
            try {
                e.initCause(c.fatal);
            } catch (Throwable t) {
                // sem a causa
            }
            return e;
        }
        boolean falha = c.falha();
        boolean viol = c.violacao();
        Juncao.Acao a;
        try {
            Parametros p = Paralelo.parametros();
            a = Juncao.decidir(falha, viol, p.aoFalhar, p.aoViolar);
        } catch (Throwable t) {
            a = falha || viol ? Juncao.Acao.PARAR : Juncao.Acao.SEGUE;
        }
        if (a == Juncao.Acao.PARAR) {
            try {
                return crash(c);
            } catch (Throwable t) {
                return new RuntimeException("paralelo: " + (falha ? "falha" : "violacao") + " na fase e a politica e parar (o motivo nao pode ser montado: "
                        + t.getClass().getName() + ")");
            }
        }
        if (a == Juncao.Acao.REBAIXAR) {
            rebaixado = falha ? "falha na fase, ao_falhar: rebaixar" : "violacao ou invariante quebrado na fase, ao_violar: rebaixar";
            try {
                if (falha && c.res != null && c.res.temFalha()) {
                    rebaixado = "falha na fase (" + c.res.falhas.get(0) + "), ao_falhar: rebaixar";
                }
                Log.erro("paralelo (" + (c.paralela ? "paralelo" : "sombra_ordenada") + "): " + rebaixado + ". A dimensao fica em serie ate o proximo boot. Confira a"
                        + " conservacao antes de religar.", null);
            } catch (Throwable t) {
                // a dimensao ja esta marcada; so o texto ficou curto
            }
        }
        return null;
    }

    private static Juncao.Resultado emergencia(List<Lote> lotes, String porque) {
        GanchosParalelo.PAINEL.emergencias++;
        Guardas.fase = Guardas.FECHADA;
        return Juncao.emergencia(lotes);
    }

    private static RuntimeException crash(Cauda c) {
        String modo = c.paralela ? "paralelo" : "sombra_ordenada";
        Juncao.Falha f = null;
        if (c.res != null) {
            for (Juncao.Falha x : c.res.falhas) {
                if (f == null || (f.erro == null && x.erro != null)) {
                    f = x;
                }
            }
        }
        String texto = f != null ? "paralelo (" + modo + "), ao_falhar: parar: " + f
                : c.falhaNaFase ? "paralelo (" + modo + "), ao_falhar: parar: um lote terminou com erro ou com a thread morta (a juncao nao chegou a registrar a falha)"
                : "paralelo (" + modo + "), ao_violar: parar: " + (c.violacoes > 0 ? c.violacoes + " violacao(oes) de guarda na fase"
                        + (c.paralela ? " (pedidos delegados: a operacao rodou na thread do servidor; veja o log)" : "") : "invariante da fase quebrado");
        Throwable causa = f != null && f.erro != null ? f.erro : new IllegalStateException(texto);
        CrashReport cr;
        try {
            cr = CrashReport.makeCrashReport(causa, f != null && f.erro != null ? "Ticking block entity" : "Hoshiestar paralelo: violacao na fase");
        } catch (Throwable t) {
            // sem crash-report (nao montou): o 'parar' vale assim mesmo, com uma excecao simples (revisao do passo 4, m1);
            // lancar daqui faria o GanchosParalelo.fimLaco tratar como erro nosso e engolir a parada
            RuntimeException e = new RuntimeException(texto + " (crash-report nao montado: " + Juncao.texto(t) + ")", causa);
            e.addSuppressed(t);
            return e;
        }
        try {
            if (f != null && f.lote != null && f.item >= 0 && f.item < f.lote.tamanho() && f.lote.tile(f.item) instanceof TileEntity) {
                ((TileEntity) f.lote.tile(f.item)).func_145828_a(cr.makeCategory("Block entity being ticked"));
            }
            CrashReportCategory cat = cr.makeCategory("Hoshiestar paralelo (Degrau B)");
            cat.addCrashSection("Modo", modo);
            cat.addCrashSection("Motivo", texto);
            cat.addCrashSection("Falhas", c.res == null ? "[]" : String.valueOf(c.res.falhas));
            if (c.fase != null) {
                cat.addCrashSection("Pedidos delegados (violacoes)", String.valueOf(c.fase.pedidos));
                cat.addCrashSection("Invariantes da fase", String.valueOf(c.fase.invariantes));
            }
        } catch (Throwable t) {
            // o crash-report sai assim mesmo
        }
        return new ReportedException(cr);
    }

    // ---- contexto do lote e tick de cada tile

    static final Ordenada.Contexto CONTEXTO = new Ordenada.Contexto() {
        @Override
        public void abrir(Lote l) {
            Guardas.regiaoAberta = l.regiao;
            GanchosParalelo.loteDaVez = l;
            Guardas.loteAberto = true;
        }

        @Override
        public void fechar() {
            GanchosParalelo.loteDaVez = null;
            Guardas.loteAberto = false;
            Guardas.regiaoAberta = -1;
            GanchosParalelo.esquecerTile();
            hoshiestar.vigia.Marcas.tile(null);
        }

        @Override
        public boolean violou() {
            return Registro.violacoesTick > 0;
        }

        @Override
        public long agora() {
            return System.nanoTime();
        }
    };

    static final Lote.Ticador TICADOR = new Lote.Ticador() {
        @Override
        public boolean vivo(Object o, boolean serie) {
            TileEntity te = (TileEntity) o;
            if (te.isInvalid()) {
                return false;
            }
            World w = te.getWorldObj(); // nunca hasWorldObj (o AM2 troca esse metodo e escreve num mapa)
            if (w == null) {
                return false;
            }
            if (!serie) {
                return true;
            }
            // lote em serie na juncao: o tile ainda e o do chunk naquela posicao (le o mapa do chunk: nao cria tile)
            if (!(w instanceof WorldServer)) {
                return false;
            }
            ChunkProviderServer cps = ((WorldServer) w).theChunkProviderServer;
            int cx = te.xCoord >> 4, cz = te.zCoord >> 4;
            if (cps == null || !cps.chunkExists(cx, cz)) {
                return false;
            }
            Chunk c = cps.provideChunk(cx, cz);
            return c != null && c.chunkTileEntityMap.get(new ChunkPosition(te.xCoord & 15, te.yCoord, te.zCoord & 15)) == te;
        }

        @Override
        public void ticar(Object o) {
            TileEntity te = (TileEntity) o;
            boolean noLote = GanchosParalelo.loteDaVez != null;
            if (noLote) {
                try {
                    GanchosParalelo.contextoTile(te.getWorldObj(), te, Guardas.regiaoAberta);
                } catch (Throwable t) {
                    GanchosParalelo.PAINEL.errosNossos++;
                }
            }
            hoshiestar.vigia.Marcas.tile(te);
            te.updateEntity(); // o tick do tile: uma excecao daqui sobe para o lote (plano, secao 9)
            if (noLote) {
                try {
                    GanchosParalelo.fimTileDoLote();
                } catch (Throwable t) {
                    GanchosParalelo.PAINEL.errosNossos++;
                }
            }
        }

        @Override
        public String descrever(Object o) {
            TileEntity te = (TileEntity) o;
            return te.getClass().getName() + " em (" + te.xCoord + ", " + te.yCoord + ", " + te.zCoord + ")";
        }
    };

    // ---- firewall (lido uma vez; o boot ja conferiu que o metodo existe quando o firewall esta presente)

    static final class Firewall {
        private static boolean lido;
        private static Method metodo;
        private static String erro;

        static Method metodo() {
            if (!lido) {
                lido = true;
                try {
                    ClassLoader cl = net.minecraft.launchwrapper.Launch.classLoader != null ? net.minecraft.launchwrapper.Launch.classLoader
                            : OrdenadaJogo.class.getClassLoader();
                    if (cl.getResource(Travas.RECURSO_FIREWALL) != null) {
                        Class<?> c = Class.forName(Travas.CLASSE_FIREWALL, false, cl);
                        Method m = c.getMethod("allowTileEntityTick", Class.forName("net.minecraft.tileentity.TileEntity", false, cl),
                                Class.forName("net.minecraft.world.World", false, cl));
                        if (Modifier.isStatic(m.getModifiers()) && m.getReturnType() == boolean.class) {
                            metodo = m;
                        } else {
                            erro = "allowTileEntityTick nao e estatico booleano";
                        }
                    }
                } catch (Throwable t) {
                    erro = "allowTileEntityTick ilegivel: " + t;
                }
            }
            if (erro != null) {
                throw new IllegalStateException("firewall presente e " + erro);
            }
            return metodo;
        }
    }

    // ---- teste: injetar quebrar (so com -Dhoshiestar.paralelo.teste=true)

    static final class Quebra {
        final TileEntity alvo;
        final Lote lote;
        final int puladosAntes, itens;
        final String desc;

        private Quebra(TileEntity alvo, Lote lote, int itens) {
            this.alvo = alvo;
            this.lote = lote;
            this.puladosAntes = lote.pulados();
            this.itens = itens;
            this.desc = TICADOR.descrever(alvo);
        }

        /** Tira o pedido e quebra o tile em serie (antes de os lotes rodarem, depois do despacho). */
        static Quebra executar(World w, List<Lote> lotes) {
            int[] q = Injecao.tirarQuebrar();
            if (q == null) {
                return null;
            }
            for (Lote l : lotes) {
                for (int i = 0; i < l.tamanho(); i++) {
                    TileEntity te = (TileEntity) l.tile(i);
                    boolean bate = q.length == 3 ? te.xCoord == q[0] && te.yCoord == q[1] && te.zCoord == q[2]
                            : te.getClass() == TileEntityChest.class && itens(te) > 0;
                    if (bate && !te.isInvalid()) {
                        Quebra qb = new Quebra(te, l, itens(te));
                        Injecao.ultimo = "quebrando " + qb.desc;
                        Log.aviso("paralelo (teste): injetar quebrar: " + qb.desc + " ja despachado para o lote da regiao " + l.regiao
                                + " (" + l.tamanho() + " tile(s)); " + qb.itens + " item(ns) dentro; quebrando em serie (func_147480_a sem o"
                                + " drop do proprio bloco: o conteudo cai no chao)");
                        w.func_147480_a(te.xCoord, te.yCoord, te.zCoord, false);
                        return qb;
                    }
                }
            }
            Injecao.devolver(q);
            return null;
        }

        void relatar() {
            boolean pulou = lote.pulados() > puladosAntes;
            String r = "injetar quebrar: " + desc + (alvo.isInvalid() ? " invalidado" : " AINDA VALIDO") + "; lote da regiao "
                    + lote.regiao + (lote.sujo() ? " sujo (rodou em serie na juncao)" : " LIMPO") + "; o tile "
                    + (pulou ? "foi pulado pela reconferencia (nao ticou)" : "NAO foi pulado") + "; " + itens + " item(ns) cairam no chao";
            Injecao.ultimo = r;
            Log.aviso("paralelo (teste): " + r);
        }

        static int itens(TileEntity te) {
            if (!(te instanceof IInventory)) {
                return 0;
            }
            IInventory inv = (IInventory) te;
            int n = 0;
            for (int i = 0; i < inv.getSizeInventory(); i++) {
                ItemStack s = inv.getStackInSlot(i);
                if (s != null) {
                    n += s.stackSize;
                }
            }
            return n;
        }
    }
}
