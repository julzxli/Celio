package app.celio.core;

import android.os.ParcelFileDescriptor;

interface IShellService {
    // Transacción reservada por Shizuku para cerrar el servicio.
    void destroy() = 16777114;

    /** Ejecuta con `sh -c`. Paquetes: canal (1 salida, 2 error, 3 fin), longitud y datos. */
    ParcelFileDescriptor exec(String command) = 1;
    ParcelFileDescriptor list(String path) = 2;
    ParcelFileDescriptor read(String path) = 3;
    ParcelFileDescriptor write(String path) = 4;
}
