# Issue #2 — Android Auto beta: Battery Saver bloqueado (plan v2, corregido)

Issue: https://github.com/Jon2G/AllowBatterySaverWhileCharging/issues/2
Fecha: 2026-12-12

## Corrección sobre la nota anterior

Jonathan confirmó: la opción está bloqueada conectado a Android Auto (beta
nueva), hay que ampliar el scope, y **nada específico de versión** (con
AA_keyboard_unlock los hooks sobre internos de gearhead se rompían en cada
release).

Lo que **no** quedó confirmado explícitamente es si Settings/QS también están
bloqueados conectado. La nota anterior en el issue lo afirmó por inferencia;
hay que corregirlo según la respuesta de Jonathan, porque los dos caminos son
distintos:

- **Solo AA bloqueado, Settings/QS OK** → el bloqueo lo decide gearhead.
  Ampliar scope a gearhead con hooks de framework estables (abajo).
- **Settings/QS también bloqueados** → ampliar scope a gearhead no lo arregla.
  Revisar primero: scope LSPosed sigue activo tras la actualización, logcat
  `AllowBSWhileCharging` (¿disparan los hooks de SystemUI/Settings?), config
  `lock_on_plugged_in`/`lock_on_power`, y si las clases Compose del QS
  cambiaron. Recién después tocar gearhead.

## Por qué el hook de sistema no se propaga a Android Auto

Revisado `MainHook.java` en main (v0.3.4):

- En `android` (system_server) solo se falsea `mIsPowered` **dentro de la
  instancia de `BatterySaverStateMachine`** y se salta la puerta de
  `PowerManagerService.setLowPowerModeInternal`. Es estado interno de ese
  objeto, no el estado de carga global del sistema.
- Settings y SystemUI se desbloquean con hooks de UI **por proceso**
  (`setEnabled(true)`, limpiar `mPluggedIn`/`isPluggedIn` en los modelos QS).
- Ninguna otra app ve un estado distinto: gearhead, si consulta
  `BatteryManager.isCharging()`, el sticky `ACTION_BATTERY_CHANGED`
  (`EXTRA_PLUGGED`/`EXTRA_STATUS`) o `PowerManager`, sigue viendo "cargando"
  y puede aplicar su propia regla. Por eso la intuición "afecta al sistema ⇒
  afecta a las apps que lo consultan" no se cumple con la arquitectura actual:
  nunca se falseó el estado de carga que las apps consultan, solo las puertas
  concretas de Battery Saver y las dos UIs conocidas.

## Estrategia sin dependencia de versión (si el bloqueo es de gearhead)

Principio: cero nombres ofuscados/internos de gearhead. Solo APIs públicas del
framework Android, que no cambian entre releases de la app, y degradación
elegante (try/catch + log) si algo no existe.

1. **Scope**: agregar `com.google.android.projection.gearhead` a
   `xposed/app/src/main/res/values/arrays.xml`, `scripts/enable-lsposed.sh`,
   README (scope/install) y descripción en `module.prop`, todo junto.
2. **Diagnóstico primero, en el mismo build**: al cargar en gearhead, loguear
   (tag `AllowBSWhileCharging`) las llamadas de framework relacionadas con
   carga: `BatteryManager.isCharging()`,
   `BatteryManager.getIntProperty(BATTERY_PROPERTY_STATUS)`. Conectado al
   auto, ver cuál se consulta al abrir la superficie bloqueada. Esto evita
   adivinar y no depende de la versión.
3. **Fake acotado al proceso gearhead**, según lo que muestre el paso 2, en
   este orden de preferencia:
   - `BatteryManager.isCharging()` → `false` solo dentro de gearhead.
   - `getIntProperty(BATTERY_PROPERTY_STATUS)` → `BATTERY_STATUS_DISCHARGING`
     solo dentro de gearhead, si el paso 2 muestra que se usa.
   - Evitar falsear el sticky `ACTION_BATTERY_CHANGED` / `Intent.getIntExtra`
     de forma genérica: es demasiado amplio y puede romper lógica propia de
     AA (carga, térmica, proyección inalámbrica). Solo si los dos anteriores
     no alcanzan, y acotado a `EXTRA_PLUGGED` en intents de batería.
4. **Riesgo a vigilar**: decirle a AA "no estás cargando" puede afectar sus
   decisiones de energía/proyección. Verificar en el auto: conexión estable,
   sin avisos nuevos, y que al desconectar todo vuelve a la normalidad.
   Si aparece un efecto secundario, gatear el fake detrás de una opción de
   config (ojo: en el proceso gearhead leer
   `/data/system/allowbatterysaverwhilecharging.conf` puede fallar por
   SELinux; si se gatea, espejar el flag en `Settings.Secure` como ya se hace
   con AOD).
5. **No tocar** los hooks actuales de system_server/Settings/SystemUI salvo
   regresión demostrada.

## Done when

- [ ] Superficie bloqueada confirmada por Jonathan (solo AA vs también
      Settings/QS) y nota del issue corregida en consecuencia.
- [ ] Con la beta actual de Android Auto y el módulo activo, la opción de
      Battery Saver deja de aparecer bloqueada conectado.
- [ ] Settings/QS siguen funcionando cargando (sin regresión).
- [ ] Ningún hook nuevo depende de nombres internos/ofuscados de gearhead;
      solo APIs públicas del framework, con degradación elegante.
- [ ] Verificado en el Pixel conectado al auto; versión beta registrada.
- [ ] Release publicada (bump `module.prop`, `CHANGELOG.md`, `update.json`)
      e issue #2 cerrado pidiendo amablemente probar la nueva versión.
