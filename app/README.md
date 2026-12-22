# app/ — la version de la app que se publica

Aquí vive lo que GitHub Actions compila y publica:

- `VERSION` — solo el número de la versión (ej. `2.31`), una línea.
- `www/` — la app completa de esa versión: `index.html` + `assets/`
  (lo pone Muse en cada publicación; es la misma copia que va dentro
  de la APK y en el zip de actualización).

Al hacer push de cambios en esta carpeta, el workflow
`.github/workflows/build-and-publish.yml` compila la APK firmada, la sube
como Release `v<VERSION>`, y commitea `app-<VERSION>.zip` + `version.json`
a la raíz del repo, de donde GitHub Pages los sirve al teléfono.

> Corrida de prueba del flujo: 2.24 (la nube compila y republica la misma version para probar el canal).

> Segunda corrida: corregido el error de sintaxis en MainActivity (onActivityResult).

> Tercera corrida: secretos de firma re-guardados con largo verificado.

> Cuarta corrida: llave regenerada en formato clasico (3DES/SHA1).
