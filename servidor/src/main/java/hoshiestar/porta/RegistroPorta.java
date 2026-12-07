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

import hoshiestar.api.Log;
import hoshiestar.api.Recursos;
import hoshiestar.config.HoshiestarConfig;
import hoshiestar.embutidos.Correcoes;
import hoshiestar.ponte21.Ponte21;

import java.util.Collections;
import java.util.Map;

/**
 * Registro da porta (fase de coremod; so JDK, config e hoshiestar.api). Le as chaves, avalia as recusas do boot e as guarda
 * em {@link Porta}. Nenhum gancho ainda (passo 3 do Degrau C).
 */
public final class RegistroPorta {

    private RegistroPorta() {
    }

    public static void registrar(HoshiestarConfig cfg, Correcoes correcoes) {
        ParametrosPorta p = ParametrosPorta.ler(cfg);
        // jars de terceiros: a lista revisada nasce vazia (passo 5 a preenche e traz a busca do SHA-256 dos jars)
        Map<String, String> encontrados = Collections.emptyMap();
        Recusas.Resultado r = Recusas.avaliar(p, Revisados.VEREDITOS, Revisados.INJECOES_EXIGIDAS, Revisados.TERCEIROS, encontrados);
        // Java 21 (passo 4): avaliado UMA vez aqui, sem trava. Porta ligada sem o pacote 65 = a porta recusa ligar, com o motivo.
        Ponte21.iniciar(cfg.j21_ligado);
        r = r.comNaoLiga(p.ligado ? Ponte21.motivoDeRecusa() : null);
        Porta.configurar(p, r);
        boolean algo = cfg.porta_ligado || cfg.leitura_ligado || cfg.gravacao_ligado;
        if (algo) {
            for (String a : p.avisos) {
                Log.aviso("porta: " + a);
            }
            for (String m : r.motivosModoForte) {
                Log.aviso("porta recusada no boot (os mundos ficam em contar): " + m);
            }
            if (r.motivoNaoLiga != null) {
                Log.aviso("porta recusa ligar (nenhum gancho dela roda): " + r.motivoNaoLiga);
            }
            for (String m : r.motivosRaio) {
                Log.aviso("porta: " + m);
            }
        } else if (cfg.paralelo_ligado && !cfg.orcamento_ligado) {
            // so o paralelo ligado: a recusa do raio por mundo nao pode ficar muda (o raio vale no mapa de regioes)
            for (String m : r.motivosRaio) {
                Log.aviso("porta: " + m);
            }
        }
        Recursos.registrar(Porta.ID, "porta de carga de chunk (Degrau C; so chaves e recusas nesta versao; hoshie porta)", cfg.porta_ligado)
                .estado(new Recursos.Estado() {
                    @Override
                    public String linha() {
                        return Porta.linhaDeEstado();
                    }

                    @Override
                    public boolean recusado() {
                        return Porta.recusado();
                    }
                });
    }
}
