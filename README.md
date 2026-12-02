# AeroSim9

Simulamos un aeropuerto en Java donde pasajeros, policías, aviones y torre de control se ejecutan como hilos. En el plano se puede seguir a los agentes por su identificador y en los tableros se puede consultar cuántos pasajeros llegan, esperan, son detenidos, abordan o terminan su viaje. Dos instancias del simulador pueden intercambiar vuelos y pasajeros mediante sockets TCP.

## Ejecutar el simulador

Usamos JDK 21 y una sesión de escritorio para las ventanas de Swing. El proyecto se compila con el JDK, sin dependencias externas. Abre PowerShell en la carpeta que contiene `Main.java` y `assets`, y ejecuta:

```powershell
New-Item -ItemType Directory -Force build | Out-Null
javac -encoding UTF-8 -d build (Get-ChildItem -File *.java).FullName
java -cp build Main
```

En la ventana inicial, elige el número de agentes, las capacidades y los tiempos. Para probar un solo aeropuerto, deja vacío **Destinos**, conserva un puerto TCP libre y pulsa **Iniciar Simulación**.

Para observar el abordaje, aumenta el tiempo de cruce de la pasarela. En el plano aparecerá el identificador del pasajero que cruza. En el tablero general podrás ver su nombre y la ocupación de la pasarela; en el tablero de estados, cuántos pasajeros están en `BOARDING`. Para observar un interrogatorio completo, configura la sala con dos espacios, uno para el policía y otro para el pasajero.

## Conectar dos aeropuertos en la misma computadora

Después de compilar, abre dos terminales en la carpeta del proyecto. Cada comando abre la configuración de un aeropuerto.

**Terminal 1**

```powershell
java -cp build Main CDMX 5001 localhost:5002
```

**Terminal 2**

```powershell
java -cp build Main GDL 5002 localhost:5001
```

Pulsa **Iniciar Simulación** en ambas ventanas. Para observar un envío, fija **Vuelos remotos** en 100 % antes de iniciar. En el panel **RED TCP** puedes cotejar los envíos del origen con las recepciones del destino. Para usar dos computadoras, sustituye `localhost` en cada comando por la dirección IP de la otra y usa un puerto TCP accesible entre ambas.

## Ejecutar las pruebas

Desde la misma carpeta, después de compilar:

```powershell
java -cp build SecurityTest
java -cp build AirportTest
```

`SecurityTest` comprueba el acceso al interrogatorio, los turnos y la cancelación. `AirportTest` comprueba los límites de pista, pasarela y asientos, además de la transferencia de pasajeros y los reintentos entre nodos. Las pruebas de red usan puertos locales libres y pueden tardar unos segundos. Cada prueba imprime una línea final que comienza con `OK:` al completarse.

## Integrantes

- Uriel Arturo Monarrez Cervantes
- Kenzo Matoo Lopez
- Carlos Santiago Cruz Diaz
- David Patricio Avalos Molinar
