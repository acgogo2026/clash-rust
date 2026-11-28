# Bundled geodata

The Android APK includes unmodified full geodata files published by
[MetaCubeX/meta-rules-dat](https://github.com/MetaCubeX/meta-rules-dat), from
[release commit 9152725ac409fbd208d04e03a7a11f1503c4555f](https://github.com/MetaCubeX/meta-rules-dat/tree/9152725ac409fbd208d04e03a7a11f1503c4555f).
Only the packaged filenames are changed where Mihomo expects a different name:

| Upstream file | Packaged file |
| --- | --- |
| geoip.metadb | geoip.metadb |
| geoip.dat | GeoIP.dat |
| geosite.dat | GeoSite.dat |
| GeoLite2-ASN.mmdb | ASN.mmdb |

The exact sizes and SHA-256 hashes are recorded in `scripts/geodata-manifest.json`.
`prepare-geodata.mjs` downloads from the fixed commit and verifies every file
before packaging. These bundled files allow initial startup with the default
geodata sources without requiring a network download.

MetaCubeX/meta-rules-dat is distributed under the GNU General Public License,
version 3. Its [source and build scripts](https://github.com/MetaCubeX/meta-rules-dat/tree/4178770badecb1b349fbcd62c737e0d7a2079729)
and [license](https://github.com/MetaCubeX/meta-rules-dat/blob/4178770badecb1b349fbcd62c737e0d7a2079729/LICENSE)
are available upstream. A copy of that license is packaged alongside this notice
as `COPYING`.

The data is compiled by MetaCubeX and its upstream contributors, including
[Loyalsoldier/geoip](https://github.com/Loyalsoldier/geoip),
[v2fly/domain-list-community](https://github.com/v2fly/domain-list-community),
[Loyalsoldier/domain-list-custom](https://github.com/Loyalsoldier/domain-list-custom),
and [blackmatrix7/ios_rule_script](https://github.com/blackmatrix7/ios_rule_script).
See the [upstream README](https://github.com/MetaCubeX/meta-rules-dat/blob/4178770badecb1b349fbcd62c737e0d7a2079729/README.md)
for the complete data-source acknowledgements.

This product includes GeoLite2 data created by MaxMind, available from
[MaxMind](https://www.maxmind.com/).
