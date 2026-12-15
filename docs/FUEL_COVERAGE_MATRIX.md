# Fuel price coverage matrix (Stage I — generated from FuelProviderRegistry)

Derived from `FuelProviderRegistry.default` by `FuelCoverageMatrix.generate()`.
Status meanings: `verified_prices` = live-probed with real bounded HTTP responses
(2026-12-15); `partial` = adapter exists, not live-verified; `requires_credentials` =
needs a user key via FuelCredentialProvider (iOS Keychain in Checkpoint 2);
`station_search_only` = stations remain discoverable via place search with
`Price unavailable`. Fixture tests never upgrade a row to live-verified, and no row
claims every station has a current price — freshness is per-station/per-grade TTL.

| ISO / subregion | Provider | Verified grades | Currency/unit | TTL | Credentials | Status | License | Surfaces |
|---|---|---|---|---|---|---|---|---|
| FR (France) | France — data.economie.gouv.fr (prix des carburants) (`fr-economie`) | DIESEL_B7, UNLEADED_95_E10, UNLEADED_95_E5, UNLEADED_98, LPG, OTHER | EUR/L | 48 h | KEYLESS_VERIFIED | verified_prices (live 1797292800000) | Etalab Open Licence | APPLE_MAPS, MAPLIBRE |
| AT (Austria) | Austria — E-Control Spritpreisrechner (`at-econtrol`) | DIESEL_B7, UNLEADED_95_E10, LPG | EUR/L | 24 h | KEYLESS_VERIFIED | verified_prices (live 1797292800000) | E-Control open data (api.e-control.at) | APPLE_MAPS, MAPLIBRE |
| SI (Slovenia) | Slovenia — Goriva.si (`si-goriva`) | UNLEADED_95_E10, DIESEL_B7, UNLEADED_98, UNLEADED_100, DIESEL_PREMIUM, LPG, CNG | EUR/L, kg | 48 h | KEYLESS_VERIFIED | verified_prices (live 1797292800000) | Goriva.si public API | APPLE_MAPS, MAPLIBRE |
| IT (Italy) | Italy — FuelWide / MIMIT Osservaprezzi (`it-fuelwide`) | UNLEADED_95_E10, UNLEADED_98, DIESEL_B7, DIESEL_PREMIUM, LPG | EUR/L | 168 h | KEYLESS_VERIFIED | verified_prices (live 1797292800000) | CC BY 4.0 (MIMIT) | APPLE_MAPS, MAPLIBRE |
| AU / WA (Western Australia) | Western Australia — FuelWide / FuelWatch (`au-wa-fuelwide`) | OTHER, UNLEADED_98, DIESEL_B7, DIESEL_PREMIUM, LPG | AUD/L | 72 h | KEYLESS_VERIFIED | verified_prices (live 1797292800000) | CC BY 4.0 (FuelWatch, Government of Western Australia) | APPLE_MAPS, MAPLIBRE |
| GB (United Kingdom) | United Kingdom — CMA Open Fuel Price Scheme (Asda feed) (`gb-cma`) | UNLEADED_95_E10, UNLEADED_95_E5, DIESEL_B7, DIESEL_PREMIUM | GBP/L | 48 h | KEYLESS_VERIFIED | verified_prices (live 1797292800000) | CMA Open Fuel Price Scheme (official open data) | APPLE_MAPS, MAPLIBRE |
| CZ (Czech Republic) | Czech Republic — MapaPump (same global registry, no Czech-first routing) (`cz-mapapump`) | UNLEADED_95_E10, UNLEADED_98, DIESEL_B7, DIESEL_PREMIUM, LPG, CNG, OTHER | CZK, EUR/L, kg | 168 h | REQUIRES_CREDENTIALS | requires_credentials | MapaPump personal, non-commercial use | APPLE_MAPS, MAPLIBRE |
| EU (Europe) | HERE Fuel Prices v3 (licensed multi-country) (`here-fuel`) | UNLEADED_95_E10, UNLEADED_95_E5, UNLEADED_98, UNLEADED_100, DIESEL_B7, DIESEL_PREMIUM, LPG, CNG, US_REGULAR_87, US_MIDGRADE_89, US_PREMIUM_91_93, OTHER | EUR, GBP, USD, CAD, AUD, CZK/L, US gal, Imp gal | 24 h | REQUIRES_CREDENTIALS | requires_credentials | HERE licensed API (user-configured key; map display per HERE terms) | APPLE_MAPS, MAPLIBRE |
| US-CA-MX (North America) | HERE Fuel Prices v3 (licensed multi-country) (`here-fuel`) | UNLEADED_95_E10, UNLEADED_95_E5, UNLEADED_98, UNLEADED_100, DIESEL_B7, DIESEL_PREMIUM, LPG, CNG, US_REGULAR_87, US_MIDGRADE_89, US_PREMIUM_91_93, OTHER | EUR, GBP, USD, CAD, AUD, CZK/L, US gal, Imp gal | 24 h | REQUIRES_CREDENTIALS | requires_credentials | HERE licensed API (user-configured key; map display per HERE terms) | APPLE_MAPS, MAPLIBRE |
| AU (Australia) | HERE Fuel Prices v3 (licensed multi-country) (`here-fuel`) | UNLEADED_95_E10, UNLEADED_95_E5, UNLEADED_98, UNLEADED_100, DIESEL_B7, DIESEL_PREMIUM, LPG, CNG, US_REGULAR_87, US_MIDGRADE_89, US_PREMIUM_91_93, OTHER | EUR, GBP, USD, CAD, AUD, CZK/L, US gal, Imp gal | 24 h | REQUIRES_CREDENTIALS | requires_credentials | HERE licensed API (user-configured key; map display per HERE terms) | APPLE_MAPS, MAPLIBRE |
| EU (Europe) | TomTom Fuel Prices (licensed multi-country) (`tomtom-fuel`) | UNLEADED_95_E10, UNLEADED_95_E5, UNLEADED_98, UNLEADED_100, DIESEL_B7, DIESEL_PREMIUM, LPG, CNG, US_REGULAR_87, US_MIDGRADE_89, US_PREMIUM_91_93, OTHER | EUR, GBP, USD, CAD, AUD, CZK, NZD/L, US gal, Imp gal | 24 h | REQUIRES_CREDENTIALS | requires_credentials | TomTom licensed API (user-configured key; map display per TomTom terms) | APPLE_MAPS, MAPLIBRE |
| US-CA-MX (North America) | TomTom Fuel Prices (licensed multi-country) (`tomtom-fuel`) | UNLEADED_95_E10, UNLEADED_95_E5, UNLEADED_98, UNLEADED_100, DIESEL_B7, DIESEL_PREMIUM, LPG, CNG, US_REGULAR_87, US_MIDGRADE_89, US_PREMIUM_91_93, OTHER | EUR, GBP, USD, CAD, AUD, CZK, NZD/L, US gal, Imp gal | 24 h | REQUIRES_CREDENTIALS | requires_credentials | TomTom licensed API (user-configured key; map display per TomTom terms) | APPLE_MAPS, MAPLIBRE |
| AU-NZ (Australia / New Zealand) | TomTom Fuel Prices (licensed multi-country) (`tomtom-fuel`) | UNLEADED_95_E10, UNLEADED_95_E5, UNLEADED_98, UNLEADED_100, DIESEL_B7, DIESEL_PREMIUM, LPG, CNG, US_REGULAR_87, US_MIDGRADE_89, US_PREMIUM_91_93, OTHER | EUR, GBP, USD, CAD, AUD, CZK, NZD/L, US gal, Imp gal | 24 h | REQUIRES_CREDENTIALS | requires_credentials | TomTom licensed API (user-configured key; map display per TomTom terms) | APPLE_MAPS, MAPLIBRE |
| AU-NZ (New Zealand (antimeridian part)) | TomTom Fuel Prices (licensed multi-country) (`tomtom-fuel`) | UNLEADED_95_E10, UNLEADED_95_E5, UNLEADED_98, UNLEADED_100, DIESEL_B7, DIESEL_PREMIUM, LPG, CNG, US_REGULAR_87, US_MIDGRADE_89, US_PREMIUM_91_93, OTHER | EUR, GBP, USD, CAD, AUD, CZK, NZD/L, US gal, Imp gal | 24 h | REQUIRES_CREDENTIALS | requires_credentials | TomTom licensed API (user-configured key; map display per TomTom terms) | APPLE_MAPS, MAPLIBRE |

## Uncovered / station-search-only examples (computed from the registry)

| Market example | Keyless price providers covering it | Credential-gated covering it | Status |
|---|---|---|---|
| Tokyo (no keyless feed registered) (JP) | — | — | station_search_only |
| São Paulo (no keyless feed registered) (BR) | — | — | station_search_only |
| Sydney, NSW (WA feed is strictly Western Australia) (AU) | — | here-fuel, tomtom-fuel | station_search_only |

Attribution strings are carried per descriptor/quote and must be reproduced verbatim
where a surface shows that feed's prices (MIMIT CC BY 4.0, FuelWatch CC BY 4.0,
Etalab Open Licence, MapaPump personal/non-commercial terms).
