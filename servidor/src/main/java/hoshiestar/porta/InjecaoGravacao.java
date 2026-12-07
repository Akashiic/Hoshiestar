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

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Degrau C, passo 2: falha de gravacao abaixo do {@code catch} de {@code RegionFile.write}. A UNICA linha em classe do
 * servidor deste passo esta no inicio do {@code try} de {@code RegionFile.write}
 * ({@code if (InjecaoPorta.TESTE) InjecaoGravacao.aoGravar(this.fileName, x, z);}): daqui, uma {@link IOException} cai no
 * {@code catch} do proprio RegionFile (so {@code printStackTrace}: o dado novo se perde calado), e uma
 * {@link RuntimeException} atravessa o RegionFile e cai no {@code catch (Exception)} de {@code AnvilChunkLoader.writeNextIO}
 * (ACL:275). A regra tambem pode DORMIR antes (gravacao lenta: a versao 1 fica "em voo" enquanto a 2 entra) e falhar
 * depois. A regra casa por mundo e chunk; o arquivo diz a regiao ({@code r.RX.RZ.mca}) e o mundo (registro de pastas) e o RegionFile passa o chunk LOCAL (0 a 31).
 *
 * <p>Aviso: dormir aqui segura o monitor do RegionFile (a gravacao e {@code synchronized}); uma leitura do mesmo arquivo
 * pela thread do servidor espera esse tempo. O teto e {@link #TETO_DORMIR_MS}. Nao cita o Minecraft.
 */
public final class InjecaoGravacao {

    public static final long TETO_DORMIR_MS = 20000L;
    /** Soma maxima de sono de TODAS as regras anotadas (ms x vezes que ainda restam): a parada nao pode ficar presa N x 20 s. */
    public static final long TETO_SONO_TOTAL_MS = 60000L;
    private static final Pattern REGIAO = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    /** Pasta do mundo (a que tem {@code region/}, absoluta e normalizada) -> numero da dimensao. Preenchida pelo jogo. */
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> PASTAS = new java.util.concurrent.ConcurrentHashMap<String, Integer>();

    /** O que a regra faz ao casar. */
    public enum Falha { NENHUMA, IO, RUNTIME }

    static final class Regra {
        final int dim, cx, cz;
        final Falha falha;
        final long dormirMs;
        final AtomicInteger restantes;
        final AtomicLong acertos = new AtomicLong();

        Regra(int dim, int cx, int cz, Falha falha, long dormirMs, int vezes) {
            this.dim = dim;
            this.cx = cx;
            this.cz = cz;
            this.falha = falha;
            this.dormirMs = dormirMs;
            this.restantes = new AtomicInteger(vezes);
        }

        boolean casa(int d, int x, int z) {
            return d == dim && (cx == InjecaoPorta.Alvo.QUALQUER || cx == x) && (cz == InjecaoPorta.Alvo.QUALQUER || cz == z);
        }

        boolean consome() {
            for (;;) {
                int r = restantes.get();
                if (r == 0) {
                    return false;
                }
                if (r < 0 || restantes.compareAndSet(r, r - 1)) {
                    return true;
                }
            }
        }

        String texto() {
            return "regra de gravacao: mundo " + dim + ", chunk (" + (cx == InjecaoPorta.Alvo.QUALQUER ? "*" : String.valueOf(cx)) + ", "
                    + (cz == InjecaoPorta.Alvo.QUALQUER ? "*" : String.valueOf(cz)) + "), "
                    + (dormirMs > 0 ? "dorme " + dormirMs + " ms e " : "") + (falha == Falha.NENHUMA ? "nao falha" : "falha com " + (falha == Falha.IO ? "IOException" : "RuntimeException"))
                    + ", restam " + (restantes.get() < 0 ? "sempre" : String.valueOf(restantes.get())) + ", acertou " + acertos.get() + " vez(es)";
        }
    }

    private static final CopyOnWriteArrayList<Regra> REGRAS = new CopyOnWriteArrayList<Regra>();
    /** Guarda do teto de sono: soma (pendente + em voo) e o 'add' da regra nova, e o consumo de regra que dorme, andam juntos neste objeto. */
    private static final Object TRAVA_SONO = new Object();
    /** Sono que ja saiu das regras (a regra foi consumida) e ainda esta dormindo agora, em ms (cada gravacao conta o ms inteiro dela). */
    private static long sonoEmVooMs;

    private InjecaoGravacao() {
    }

    /** Anota uma regra. {@code vezes} < 0 = sempre. Devolve a recusa, ou null. */
    public static String adicionar(int dim, int cx, int cz, Falha falha, long dormirMs, int vezes) {
        if (!InjecaoPorta.TESTE) {
            return "injetar so existe com -D" + InjecaoPorta.PROPRIEDADE + "=true";
        }
        if (dormirMs < 0 || dormirMs > TETO_DORMIR_MS) {
            return "ms fora de 0 a " + TETO_DORMIR_MS + " (dormir segura o monitor do RegionFile)";
        }
        if (falha == Falha.NENHUMA && dormirMs == 0) {
            return "regra sem efeito (nem falha, nem dorme)";
        }
        // checar e anotar numa tacada so (sem checar-depois-agir): varias threads anotando ao mesmo tempo nao passam do teto
        synchronized (TRAVA_SONO) {
            long pendente = sonoPendenteMs();
            long emVoo = sonoEmVooMs;
            if (dormirMs > 0 && (vezes < 0 || pendente + emVoo + dormirMs * (long) vezes > TETO_SONO_TOTAL_MS)) {
                return "sono total (ms x vezes, SOMADO com as regras que ainda restam: " + pendente + " ms, e com o sono ja em voo: " + emVoo + " ms) acima de "
                        + TETO_SONO_TOTAL_MS + " ms, ou vezes=sempre com sono: cada gravacao seguraria o monitor do RegionFile e o 'stop' ficaria preso (use 'injetar limpar' para zerar)";
            }
            REGRAS.add(new Regra(dim, cx, cz, falha, dormirMs, vezes == 0 ? 1 : vezes));
        }
        InjecaoPorta.contar("armou.gravacao");
        return null;
    }

    public static void limpar() {
        synchronized (TRAVA_SONO) {
            REGRAS.clear();
        }
    }

    /** Sono ja em voo (regra consumida, gravacao dormindo), em ms. */
    public static long sonoEmVooMs() {
        synchronized (TRAVA_SONO) {
            return sonoEmVooMs;
        }
    }

    /**
     * Consome uma vez a regra e, se ela dorme, passa o sono de "pendente" para "em voo" no mesmo bloco da soma do teto:
     * o sono nunca some da conta entre uma coisa e a outra.
     */
    private static boolean consumirContandoSono(Regra r) {
        synchronized (TRAVA_SONO) {
            if (!r.consome()) {
                return false;
            }
            if (r.dormirMs > 0) {
                sonoEmVooMs += r.dormirMs;
            }
            return true;
        }
    }

    /** Sono que as regras anotadas ainda podem causar: soma de ms x vezes restantes (regra "sempre" nao dorme: e recusada). */
    public static long sonoPendenteMs() {
        long t = 0L;
        for (Regra r : REGRAS) {
            int rest = r.restantes.get();
            if (r.dormirMs > 0 && rest > 0) {
                t += r.dormirMs * (long) rest;
            }
        }
        return t;
    }

    static List<String> descrever() {
        List<String> o = new ArrayList<String>();
        for (Regra r : REGRAS) {
            o.add(r.texto());
        }
        return o;
    }

    private static String normal(File pasta) {
        return pasta.getAbsoluteFile().toPath().normalize().toString();
    }

    /**
     * O jogo diz qual pasta e de qual dimensao (a pasta que tem {@code region/}: {@code AnvilChunkLoader.chunkSaveLocation}).
     * A pasta vem do provedor de cada mundo, entao vale para mundo de mod que usa outro nome ({@code getSaveFolder()}).
     */
    public static void registrarPasta(File pasta, int dim) {
        if (pasta != null) {
            PASTAS.put(normal(pasta), dim);
        }
    }

    /**
     * Tira a(s) regra(s) de mundo inteiro (curinga em x e z) desta dimensao: pedido recusado, ou mundo que acabou de descarregar
     * (a regra "sempre" do 'injetar dimensao' ou de 'injetar gravar ... * *' nao pode ficar ligada depois do descarregamento: o proximo
     * carregamento do mundo gravaria com falha). Regra de um chunk so nao e tocada. Devolve quantas tirou.
     */
    public static int removerMundoInteiro(int dim) {
        int n = 0;
        for (Regra r : REGRAS) {
            if (r.dim == dim && r.cx == InjecaoPorta.Alvo.QUALQUER && r.cz == InjecaoPorta.Alvo.QUALQUER) {
                if (REGRAS.remove(r)) {
                    n++;
                }
            }
        }
        return n;
    }

    /**
     * {dim, chunkX, chunkZ} de uma gravacao, ou null se o nome do arquivo nao e {@code r.X.Z.mca} ou se a pasta nao foi
     * registrada (pasta desconhecida nao casa com regra nenhuma; {@link #aoGravar} so a conta).
     */
    static int[] chave(File arquivo, int xLocal, int zLocal) {
        if (arquivo == null) {
            return null;
        }
        Matcher m = REGIAO.matcher(arquivo.getName());
        if (!m.matches()) {
            return null;
        }
        File pasta = arquivo.getParentFile(); // .../region
        File mundo = pasta == null ? null : pasta.getParentFile();
        Integer dim = mundo == null ? null : PASTAS.get(normal(mundo));
        if (dim == null) {
            return null;
        }
        return new int[] {dim, Integer.parseInt(m.group(1)) * 32 + xLocal, Integer.parseInt(m.group(2)) * 32 + zLocal};
    }

    /**
     * O gancho de {@code RegionFile.write} (thread que grava: File IO Thread, ou a principal na gravacao sincrona; dentro do
     * monitor do arquivo e dentro do {@code try}). Sem regra, so conta. Lanca a falha pedida; a {@link IOException} cai no
     * {@code catch} do RegionFile.
     */
    public static void aoGravar(File arquivo, int xLocal, int zLocal) throws IOException {
        if (!InjecaoPorta.TESTE) {
            return;
        }
        InjecaoPorta.contar("gravacao.vista");
        if (REGRAS.isEmpty()) {
            return;
        }
        int[] k = chave(arquivo, xLocal, zLocal);
        if (k == null) {
            InjecaoPorta.contar("gravacao.pasta_desconhecida"); // nome fora do padrao ou pasta que o jogo ainda nao registrou
            return;
        }
        for (Regra r : REGRAS) {
            if (!r.casa(k[0], k[1], k[2]) || !consumirContandoSono(r)) {
                continue;
            }
            r.acertos.incrementAndGet();
            String onde = "mundo " + k[0] + ", chunk (" + k[1] + ", " + k[2] + ")";
            if (r.dormirMs > 0) {
                try {
                    InjecaoPorta.contar("gravacao.lenta");
                    InjecaoPorta.registrar("gravacao lenta: " + onde + " dorme " + r.dormirMs + " ms dentro do monitor do RegionFile (versao em voo)");
                    Thread.sleep(r.dormirMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    synchronized (TRAVA_SONO) {
                        sonoEmVooMs -= r.dormirMs;
                    }
                }
            }
            if (r.falha == Falha.IO) {
                InjecaoPorta.contar("gravacao.falha_io");
                InjecaoPorta.registrar("gravacao: IOException injetada em " + onde + " (cai no catch do proprio RegionFile; o dado desta versao se perde)");
                throw new IOException("[porta-teste] falha de gravacao injetada em " + onde);
            }
            if (r.falha == Falha.RUNTIME) {
                InjecaoPorta.contar("gravacao.falha_runtime");
                InjecaoPorta.registrar("gravacao: RuntimeException injetada em " + onde + " (atravessa o RegionFile; cai no catch de AnvilChunkLoader.writeNextIO, ACL:275)");
                throw new IllegalStateException("[porta-teste] erro que nao e IOException na gravacao de " + onde);
            }
            return;
        }
    }
}
