#!/usr/bin/env bash
# Rebuilds java/core/src/main/resources/prism/core/roots.pem from the system's Mozilla CA list
# (Debian/Ubuntu: /etc/ssl/certs). These are the roots Get plugins trusts on top of Java's own.
set -euo pipefail
OUT="$(dirname "$0")/../java/core/src/main/resources/prism/core/roots.pem"
ROOTS="ISRG_Root_X1 ISRG_Root_X2 GTS_Root_R1 GTS_Root_R3 GTS_Root_R4 DigiCert_Global_Root_G2 DigiCert_Global_Root_G3
USERTrust_RSA_Certification_Authority USERTrust_ECC_Certification_Authority
Sectigo_Public_Server_Authentication_Root_R46 Sectigo_Public_Server_Authentication_Root_E46"
{
    echo "# Root certificates Get plugins also trusts, for old Java 8 builds (like the Minecraft launcher's"
    echo "# 8u51) that came out before these roots did. From the Mozilla CA list; refresh with tools/roots.sh."
    for c in $ROOTS; do echo "# $c"; cat "/etc/ssl/certs/$c.pem"; done
} > "$OUT"
grep -c "BEGIN CERT" "$OUT"
