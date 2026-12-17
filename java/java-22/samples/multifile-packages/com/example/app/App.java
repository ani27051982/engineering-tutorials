/*
 * Sample for JEP 458 with packages. Run from the module folder with:
 *
 *     java samples/multifile-packages/com/example/app/App.java
 *
 * Author: Animesh Kumar Dubey
 *
 * Because App is in package com.example.app, the launcher treats samples/multifile-packages as
 * the root of the source tree and finds com.example.util.Text in
 * samples/multifile-packages/com/example/util/Text.java, exactly like javac's -sourcepath.
 */
package com.example.app;

import com.example.util.Text;

/**
 * Entry point in a package.
 *
 * <p>The launcher derives the source root from the package name and finds com.example.util.Text.
 *
 * @author Animesh Kumar Dubey
 */
public class App {

    /** Uses a helper class from another package of the same source tree. */
    public static void main(String[] args) {
        System.out.println(Text.banner("multi-file launch"));
    }
}
