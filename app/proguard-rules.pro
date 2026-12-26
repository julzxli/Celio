# Se llaman desde fuera del proceso, por nombre.
-keep class app.celio.core.Native { native <methods>; }
-keep class app.celio.core.ShellService { <init>(...); }
-keep class app.celio.core.AppLister { public static void main(java.lang.String[]); }
