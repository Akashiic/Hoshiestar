#!/usr/bin/env python3
"""Hoshiestar - Degrau C, passo 2: caminho das ferramentas comuns (tools/ na raiz do repositorio ou HOSHIE_TOOLS)."""
import os
import sys

AQUI = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.environ.get("HOSHIE_TOOLS") or os.path.abspath(os.path.join(AQUI, "..", "..", "..", "..", "..", "tools"))
if TOOLS not in sys.path:
    sys.path.insert(0, TOOLS)
