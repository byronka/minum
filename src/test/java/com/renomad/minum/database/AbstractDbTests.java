package com.renomad.minum.database;

import com.renomad.minum.logging.TestLogger;
import com.renomad.minum.state.Context;
import com.renomad.minum.testing.TestFramework;
import org.junit.*;
import org.junit.rules.TestWatcher;
import org.junit.runner.Description;

import java.io.IOException;

import static com.renomad.minum.testing.TestFramework.assertEquals;

public class AbstractDbTests {


    static private Context context;
    static private TestLogger logger;

    @BeforeClass
    public static void init() {
        context = TestFramework.buildTestingContext("AbstractDbTests");
        logger = (TestLogger)context.getLogger();
    }

    @AfterClass
    public static void cleanup() {
        TestFramework.shutdownTestingContext(context);
    }

    @Rule(order = Integer.MIN_VALUE)
    public TestWatcher watchman = new TestWatcher() {
        protected void starting(Description description) {
            logger.test(description.toString());
        }
    };

    /**
     * What do we see when we "toString" an AbstractDb?
     */
    @Test
    public void testAbstractDbToString() throws IOException {
        AbstractDb<DbTests.Foo> myDatabase = context.getDb("sampleDb", DbTests.Foo.INSTANCE);
        assertEquals(myDatabase.toString(), "DbClassic. type=Foo, dbDirectory=out/simple_db/sampleDb");
        myDatabase.stop();

        AbstractDb<DbTests.Foo> myDatabase2 = context.getDb2("sampleDbEngine2", DbTests.Foo.INSTANCE);
        assertEquals(myDatabase2.toString(), "DbEngine2. type=Foo, dbDirectory=out/simple_db/sampleDbEngine2");
        myDatabase2.stop();
    }

    /**
     * What do we see when we "toString" a database when declared as its own type?
     */
    @Test
    public void testDbClassicToString() {
        Db<DbTests.Foo> myDatabase = context.getDb("sampleDb", DbTests.Foo.INSTANCE);
        assertEquals(myDatabase.toString(), "DbClassic. type=Foo, dbDirectory=out/simple_db/sampleDb");
        myDatabase.stop();
    }

    /**
     * What do we see when we "toString" a database when declared as its own type?
     */
    @Test
    public void testDbEngine2ToString() throws IOException {
        DbEngine2<DbTests.Foo> myDatabase2 = context.getDb2("sampleDbEngine2", DbTests.Foo.INSTANCE);
        assertEquals(myDatabase2.toString(), "DbEngine2. type=Foo, dbDirectory=out/simple_db/sampleDbEngine2");
        myDatabase2.stop();
    }
}
