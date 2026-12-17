#!/usr/bin/env bash
# Imprime un nombre de corrida nuevo, c<AAAAMMDD-HHMM>. Se genera en una PC y se escribe igual en las otras tres:
# si alguna se equivoca, su MainServer aborta con un mensaje claro.
date +c%Y%m%d-%H%M
