package com.renomad.minum.database;

import com.renomad.minum.logging.*;
import com.renomad.minum.state.Constants;
import com.renomad.minum.state.Context;
import com.renomad.minum.testing.StopwatchUtils;
import com.renomad.minum.testing.TestFramework;
import com.renomad.minum.utils.*;
import org.junit.*;
import org.junit.rules.TestWatcher;
import org.junit.runner.Description;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import static com.renomad.minum.database.DbEngine2Tests.Foo.INSTANCE;
import static com.renomad.minum.database.DatabaseChangeAction.DELETE;
import static com.renomad.minum.database.DatabaseChangeAction.UPDATE;
import static com.renomad.minum.testing.TestFramework.*;
import static com.renomad.minum.utils.SerializationUtils.deserializeHelper;
import static com.renomad.minum.utils.SerializationUtils.serializeHelper;
import static java.util.stream.IntStream.range;

public class DbEngine2Tests {
    static private Context context;
    static private TestLogger logger;
    static private IFileUtils fileUtils;
    static Path foosDirectory = Path.of("out/simple_db_for_engine2_tests/engine2/foos");
    static Path fubarDirectory = Path.of("out/simple_db_for_engine2_tests/engine2/fubar");

    /**
     * The time we will wait for the asynchronous actions
     * to finish before moving to the next test.
     */
    static private final int FINISH_TIME = 50;

    @BeforeClass
    public static void init() {
        context = buildTestingContext("DbEngine2Tests");
        logger = (TestLogger)context.getLogger();
        fileUtils = new FileUtils(logger, context.getConstants());
    }

    @AfterClass
    public static void cleanup() {
        shutdownTestingContext(context);
    }

    @Rule(order = Integer.MIN_VALUE)
    public TestWatcher watchman = new TestWatcher() {
        protected void starting(Description description) {
            logger.test(description.toString());
        }
    };

    /**
     * what happens if we try deleting a file that doesn't exist?
     */
    @Test
    public void test_Edge_DeleteFileDoesNotExist() throws IOException {
        // clear out the directory to start
        Path dbPathForTest = foosDirectory.resolve("test_Edge_DeleteFileDoesNotExist");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        final var db_throwaway = new DbEngine2<>(dbPathForTest, context, INSTANCE);

        var ex = assertThrows(DbException.class, () -> db_throwaway.delete(new Foo(123, 123, "")));
        assertEquals(ex.getMessage(), "failed to delete data Foo{index=123, a=123, b=''}");
        assertEquals(ex.getCause().getMessage(), "no data was found with index of 123");

        db_throwaway.stop();
        MyThread.sleep(FINISH_TIME);
    }

    /**
     * Test read and write.
     * <p>
     *      The database is mainly focused on in-memory, with eventual
     *      disk persistence.  With that in mind, the files are only
     *      read from disk once - the first time they are needed.  From
     *      there, all disk operations are writes.
     * </p>
     * <p>
     *      This test will try writing and reading in various ways to exercise
     *      many of the ways the database can be used.
     * </p>
     * <p>
     *     Namely, the first load of data for any particular {@link DbEngine2} class
     *     can occur when the database is asked to analyze data, or to
     *     write, update, or delete.
     * </p>
     */
    @Test
    public void test_Db_Write_and_Read() throws IOException {
        // in this test, we're stopping and starting our database
        // over and over - a very unnatural activity.  We need to
        // provide sleep time for the actions to finish before
        // moving to the next step.
        int stepDelay = 40;

        for (int i = 0; i < 3; i++) {
            Path dbPathForTest = foosDirectory.resolve("test_Db_Write_and_Read");
            fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
            var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
            MyThread.sleep(stepDelay);
            Foo foo1 = new Foo(0, 2, "a");
            Foo foo2 = new Foo(0, 3, "b");

            // first round - adding to an empty database
            db.write(foo1);
            var foos = db.values().stream().toList();
            assertEquals(foos.size(), 1);
            assertEquals(foos.getFirst(), foo1);
            db.stop();
            MyThread.sleep(stepDelay);

            // second round - adding to a database that has stuff on disk
            var db2 = new DbEngine2<>(dbPathForTest, context, INSTANCE);
            db2.write(foo2);
            MyThread.sleep(stepDelay);

            var foos2 = db2.values().stream().toList();
            assertEquals(foos2.size(), 2);
            assertEquals(foos2.get(0), foo1);
            assertEquals(foos2.get(1), foo2);
            db2.stop();
            MyThread.sleep(stepDelay);

            // third round - reading from a database that has yet to read from disk
            var db3 = new DbEngine2<>(dbPathForTest, context, INSTANCE);
            var foos3 = db3.values().stream().toList();
            assertEquals(foos3.size(), 2);
            assertEquals(foos3.get(0), foo1);
            assertEquals(foos3.get(1), foo2);
            db3.stop();
            MyThread.sleep(stepDelay);

            // fourth round - deleting from a database that has yet to read from disk
            var db4 = new DbEngine2<>(dbPathForTest, context, INSTANCE);
            db4.delete(foo2);
            var foos4 = db4.values().stream().toList();
            assertEquals(foos4.size(), 1);
            assertEquals(foos4.getFirst(), foo1);
            db4.stop();
            MyThread.sleep(stepDelay);

            // fifth round - updating an item in a database that has not yet read from disk
            var db5 = new DbEngine2<>(dbPathForTest, context, INSTANCE);
            var updatedFoo1 = new Foo(1, 42, "update");
            db5.write(updatedFoo1);
            var foos5 = db5.values().stream().toList();
            assertEquals(foos5.size(), 1);
            assertEquals(foos5.getFirst(), updatedFoo1);
            db5.stop();
            MyThread.sleep(stepDelay);

            // sixth round - if we delete, it will reset the next index to 1
            var db6 = new DbEngine2<>(dbPathForTest, context, INSTANCE);
            db6.delete(updatedFoo1);
            var foos6 = db6.values().stream().toList();
            assertEquals(foos6.size(), 0);

            Foo newData = db6.write(new Foo(0, 1, "new data"));
            assertEquals(newData.index, 1L);

            db6.delete(newData);

            db6.stop();
            MyThread.sleep(stepDelay);
        }
    }

    /**
     * If we command the database to delete a file that does
     * not exist, it should throw an exception
     */
    @Test
    public void test_Db_Delete_EdgeCase_DoesNotExist() throws IOException {
        fileUtils.deleteDirectoryRecursivelyIfExists(foosDirectory.resolve("test_Db_Delete_EdgeCase_DoesNotExist"));
        var db = new DbEngine2<>(foosDirectory.resolve("test_Db_Delete_EdgeCase_DoesNotExist"), context, INSTANCE);
        var ex = assertThrows(DbException.class, () -> db.delete(new Foo(1, 2, "a")));
        assertEquals(ex.getMessage(), "failed to delete data Foo{index=1, a=2, b='a'}");
        assertEquals(ex.getCause().getMessage(), "no data was found with index of 1");
        MyThread.sleep(FINISH_TIME);
    }

    /**
     * If we command the database to delete data that is null,
     * an exception will be thrown
     */
    @Test
    public void test_Db_Delete_EdgeCase_NullValue() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("test_Db_Delete_EdgeCase_NullValue");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        var ex = assertThrows(DbException.class, () -> db.delete(null));
        assertEquals(ex.getMessage(), "Incoming data was null");
    }

    /**
     * Investigate race conditions
     * <p>
     *     This is NOT a test.  It is a program that lets us experiment with how
     *     threading works in the database, where we use the debugger to examine
     *     certain situations.
     * </p>
     * <p>
     *     If two different threads are running, and end up calling
     *     update and delete at the exact same time, there is a possibility
     *     we could crash.
     * </p>
     * <p>
     *     This code is a laboratory for examining how threads interact
     *     inside the database code.  Use this in debugging mode.
     * </p>
     */
    @Ignore("This is used as a laboratory for investigating threads.  It is not a test")
    public void test_Db_RaceConditionLaboratory() throws ExecutionException, InterruptedException, IOException {
        // prepare a database instance
        Path dbPathForTest = foosDirectory.resolve("test_Db_RaceConditionLaboratory");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var myDatabase = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        ExecutorService executor = Executors.newFixedThreadPool(4);

        // create our "racers".  On your marks!

        var foo = new Foo(0, 42, "hi I am foo");

        Runnable racer1Writer = () -> {
            Thread.currentThread().setName("racer1_writer");
            myDatabase.write(foo);
        };

        Runnable racer2Updater = () -> {
            Thread.currentThread().setName("racer2_updater");
            myDatabase.write(foo);
        };

        Runnable racer3Deleter = () -> {
            Thread.currentThread().setName("racer3_deleter");
            myDatabase.delete(foo);
        };


        Future<?> racer1WriterFuture = executor.submit(racer1Writer);
        Future<?> racer2UpdaterFuture = executor.submit(racer2Updater);
        Future<?> racer3DeleterFuture = executor.submit(racer3Deleter);

        racer1WriterFuture.get();
        racer2UpdaterFuture.get();
        racer3DeleterFuture.get();
    }

    @Test
    public void testWriteDeserializationComplaints() throws IOException {
        Path dbPathForTest = fubarDirectory.resolve("testWriteDeserializationComplaints");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, new Fubar3(0, 0, ""));

        var ex = assertThrows(DbException.class, () -> db.write(new Fubar3(0, 2, "a")));
        assertEquals(ex.getMessage(), "failed to write data Fubar{index=1, a=2, b='a'}");
        assertEquals(ex.getCause().getMessage(), "the serialized form of data must not be blank. Is the serialization code written properly? Our datatype: Fubar{index=0, a=0, b=''}");
    }

    @Test
    public void testWriteDeserializationComplaints2() throws IOException {
        Path dbPathForTest = fubarDirectory.resolve("testWriteDeserializationComplaints2");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, new Fubar2(0, 0, ""));

        var ex = assertThrows(DbException.class, () -> db.write(new Fubar2(0, 2, "a")));
        assertEquals(ex.getMessage(), "failed to write data Fubar{index=1, a=2, b='a'}");
        assertEquals(ex.getCause().getMessage(), "the serialized form of data must not be blank. Is the serialization code written properly? Our datatype: Fubar{index=0, a=0, b=''}");
    }


    /**
     * Now that {@link DbEngine2#write(DbData)} has subsumed the capabilities
     * of update, it must not create a new data entry if there is no
     * existing data at that index.
     * <p>
     *     Putting it another way - the only way to create new data entries
     *     is to provide an object inheriting from DbData with an index of
     *     0.  Any other value will cause an exception.
     * </p>
     */
    @Test
    public void testWrite_PositiveIndexNotExisting() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testWrite_PositiveIndexNotExisting");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);

        Foo foo1 = new Foo(1, 2, "a");

        var ex = assertThrows(DbException.class,
                "failed to write data Foo{index=1, a=2, b='a'}",
                () -> db.write(foo1));
        assertEquals(ex.getCause().getMessage(), "Positive indexes are only allowed when updating existing data. Index: 1");
        db.stop();
        MyThread.sleep(FINISH_TIME);
    }

    @Test
    public void testWrite_NegativeIndex() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testWrite_NegativeIndex");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);

        Foo foo1 = new Foo(-1, 2, "a");

        assertThrows(DbException.class, "Negative indexes are disallowed", () -> db.write(foo1));
        db.stop();
        MyThread.sleep(FINISH_TIME);
    }

    /**
     * This is TDD code to develop "indexed" data.
     * Database indexing is a technique used to speed up data retrieval operations in a
     * database. It's like having an index in a book that helps you quickly find specific
     * information without scanning the entire book.
     */
    @Test
    public void testCreateIndexes() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testCreateIndexes");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        MyThread.sleep(20);

        db.registerIndex("indexes_by_a_value", x -> String.valueOf(x.getA()));
        Foo originalFoo = new Foo(0, 456, "for testing indexes");
        db.write(originalFoo);

        // This is a later step - where we already have an index in place,
        // and we wish to get data much faster than requiring a table scan.
        // in many cases, like here, we might expect to only find one item,
        // so we could getFirst() on the data.  In others, like searching
        // for favorite ice cream among thousands of people, we would
        // anticipate having to follow up with a search in the much smaller
        // group found.
        Foo resultantFoo = List.copyOf(db.getIndexedData("indexes_by_a_value", "456")).getFirst();
        assertEquals(originalFoo, resultantFoo);

        // after deleting an item, it shouldn't appear in the index
        db.delete(originalFoo);

        assertTrue(db.getIndexedData("indexes_by_a_value", "456").isEmpty());
    }


    /**
     * In {@link #testCreateIndexes()} we looked at a situation of the
     * index representing 1-to-1 data - an identifier pointing at one object,
     * and vice-versa.
     * <br>
     * But, another way this works is for partitioning data.  Let's say there
     * are a hundred pieces of data, having a property of "color".  And, let's
     * say there are 10 colors split amongst those 100 pieces of data.  In that
     * case, if we index by color, it's not 1-to-1 but it does help us find
     * a grouping by color to make our search more performant - so we only
     * end up searching through, let's say, "orange", rather than everything.
     * <br>
     * In this case we'll partition by number.
     */
    @Test
    public void testIndexesOnPartitionedData() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testIndexesOnPartitionedData");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        MyThread.sleep(20);

        db.registerIndex("indexes_by_a_value", x -> String.valueOf(x.getA()));
        db.write(new Foo(0, 10, "for testing indexes"));
        db.write(new Foo(0, 10, "for testing indexes"));
        db.write(new Foo(0, 10, "for testing indexes"));
        db.write(new Foo(0, 20, "for testing indexes"));
        db.write(new Foo(0, 20, "for testing indexes"));
        db.write(new Foo(0, 20, "for testing indexes"));
        Foo thirdToLastFoo = db.write(new Foo(0, 30, "for testing indexes"));
        Foo penultimateFoo = db.write(new Foo(0, 30, "for testing indexes"));
        Foo lastFoo = db.write(new Foo(0, 30, "for testing indexes"));

        assertEquals(db.getIndexedData("indexes_by_a_value", "30").size(), 3);

        // after deleting an item, it shouldn't appear in the index
        db.delete(lastFoo);

        assertEquals(db.getIndexedData("indexes_by_a_value", "30").size(), 2);

        // now there's two left. Kill them.
        db.delete(penultimateFoo);
        db.delete(thirdToLastFoo);

        assertTrue(db.getIndexedData("indexes_by_a_value", "30").isEmpty());
    }

    /**
     * Let's see the difference in performance using indexes.
     * <br>
     * We'll create 1000 elements in a database, each with a random
     * UUID value as a propertly.  Then, we'll try repeatedly getting
     * a particular item by uuid, and compare that to getting using
     * the index.
     */
     @Test
    public void testIndexSpeedDifference() throws IOException {
        Path path = Path.of("out/simple_db/bar");
        fileUtils.deleteDirectoryRecursivelyIfExists(path);
        var db = new DbEngine2<>(path, context, new Bar(0, new UUID(0,0)));
        db.registerIndex("identifier", x -> x.getIdentifier().toString());

        List<UUID> uuids = new ArrayList<>();
        int collectionSize = 10;
        for (int i = 0; i < collectionSize; i++) {
            UUID uuid = UUID.randomUUID();
            uuids.add(uuid);
            Bar bar = new Bar(0, uuid);
            db.write(bar);
        }


        // now we have data.  Let's see how long it takes if we search
        // for items, using a scan, and comparing strings.

        StopwatchUtils stopwatchUtilsScanning = new StopwatchUtils().startTimer();
        for (int i = 0; i < 10; i++) {
            Collections.shuffle(uuids);
            for (UUID uuid : uuids) {
                Bar bar = SearchUtils.findExactlyOne(db.values().stream(), x -> x.identifier.toString().equals(uuid.toString()));
                assertEquals(bar.identifier, uuid);
            }
        }
        long timeInMillisForScan = stopwatchUtilsScanning.stopTimer();
        System.out.println("It took this long, in millis, to scan for unique items: " + timeInMillisForScan);
        // initial testing: this took about 850 milliseconds for a collection size of 1000


        StopwatchUtils stopwatchUtilsIndexed = new StopwatchUtils().startTimer();
        for (int i = 0; i < 10; i++) {
            Collections.shuffle(uuids);
            for (UUID uuid : uuids) {
                Bar bar = db.getIndexedData("identifier", uuid.toString()).stream().findFirst().orElseThrow();
                assertEquals(bar.identifier, uuid);
            }
        }
        long timeInMillisForIndex = stopwatchUtilsIndexed.stopTimer();
        System.out.println("It took this long, in millis, to get unique items by index: " + timeInMillisForIndex);
        // initial testing: this part took about 10 milliseconds.  Around 100x faster!
    }

    /**
     * Handling the situation well when a user tries to get data by an index, but
     * that index hasn't been registered.  Maybe it would be good at that point
     * in the error message to include the registered indexes.
     */
    @Test
    public void testIndex_NegativeCase_RequestingWithNoIndexRegistered() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testIndex_NegativeCase_RequestingWithNoIndexRegistered");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        db.write(new Foo(0, 1, "for testing"));

        var ex = assertThrows(DbException.class, () -> db.getIndexedData("indexes_by_a_value", "30"));
        assertEquals(ex.getMessage(), "There is no index registered on the database Db<Foo> with a name of \"indexes_by_a_value\"");
    }

    /**
     * If a user tries registering the same index on the same database twice,
     * throw an exception.  There's never a need to do that and it makes things confusing.
     */
    @Test
    public void testIndex_NegativeCase_RegisteringSameIndexTwice() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testIndex_NegativeCase_RegisteringSameIndexTwice");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        db.registerIndex("index", x -> x.b);
        var ex = assertThrows(DbException.class, () -> db.registerIndex("index", x -> ""));
        assertEquals(ex.getMessage(), "It is forbidden to register the same index more than once.  Duplicate index: \"index\"");
    }

    /**
     * A totally normal and expected use is to have multiple indexes available
     * for a database. Even if the different indexes have identical algorithms,
     * it's all good.
     */
    @Test
    public void testIndex_EdgeCase_MultipleIndexes() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testIndex_EdgeCase_MultipleIndexes");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        db.registerIndex("index", x -> x.b);
        assertTrue(db.registerIndex("foo", x -> x.b) != null);
    }

    /**
     * If the user requests, a list of registered indexes can be returned,
     * maybe useful for debugging
     */
    @Test
    public void testIndex_GetListOfIndexes() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testIndex_GetListOfIndexes");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        db.registerIndex("index", x -> x.b);
        db.registerIndex("foo", x -> x.b);
        Set<String> indexes = db.getSetOfIndexes();
        assertEquals(Set.of("index", "foo"), indexes);
    }

    /**
     * If the user tries registering an index with a null value, complain
     */
    @Test
    public void testIndex_NegativeCase_IndexNameNull() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testIndex_NegativeCase_IndexNameNull");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        var ex = assertThrows(DbException.class, () -> db.registerIndex(null, x -> x.b));
        assertEquals(ex.getMessage(), "When registering an index, value must be a non-empty string");
    }

    /**
     * If a user tries to register an index with an empty string, complain
     */
    @Test
    public void testIndex_NegativeCase_IndexNameEmptyString() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testIndex_NegativeCase_IndexNameEmptyString");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        var ex = assertThrows(DbException.class, () -> db.registerIndex("", x -> x.b));
        assertEquals(ex.getMessage(), "When registering an index, value must be a non-empty string");
    }

    /**
     * A partitioning / indexing algorithm must be provided
     */
    @Test
    public void testIndex_NegativeCase_PartitioningAlgorithmNull() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testIndex_NegativeCase_PartitioningAlgorithmNull");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        var ex = assertThrows(DbException.class, () -> db.registerIndex("index", null));
        assertEquals(ex.getMessage(), "When registering an index, the partitioning algorithm must not be null");
    }

    /**
     * When the partitioning algorithm is applied, if an error occurs, make
     * clear to the user.
     */
    @Test
    public void testIndex_NegativeCase_ExceptionThrownByPartitionAlgorithm() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testIndex_NegativeCase_ExceptionThrownByPartitionAlgorithm");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        db.registerIndex("indexes_by_a_value", x -> String.valueOf(0/0));
        var ex = assertThrows(DbException.class, () -> db.write(new Foo(0, 30, "for testing indexes")));
        assertEquals(ex.getMessage(), "failed to write data Foo{index=1, a=30, b='for testing indexes'}");
        assertEquals(ex.getCause().getMessage(), "/ by zero");
    }

    @Test
    public void testSearchUtils_ShouldAccommodateUsingIndexes() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testSearchUtils_ShouldAccommodateUsingIndexes");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        db.registerIndex("indexes_by_a_value", x -> String.valueOf(x.getA()));
        Foo foo = db.write(new Foo(0, 1, "for testing"));
        Foo indexesByAValue = db.findExactlyOne("indexes_by_a_value", "1");
        assertEquals(foo, indexesByAValue);
    }

    @Test
    public void testSearchUtils_SearchFindsNothing() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testSearchUtils_SearchFindsNothing");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        db.registerIndex("indexes_by_a_value", x -> String.valueOf(x.getA()));
        db.write(new Foo(0, 1, "for testing"));
        Foo indexesByAValue = db.findExactlyOne("indexes_by_a_value", "2");
        assertTrue(indexesByAValue == null);
    }

    /**
     * Ensure that when updating data in the database (versus initial creation)
     * that the indexes work as expected
     */
    @Test
    public void testIndex_Update() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testIndex_Update");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        db.registerIndex("indexes_by_a_value", x -> String.valueOf(x.getA()));
        Foo foo = db.write(new Foo(0, 1, "for testing"));
        Foo indexesByAValue = db.findExactlyOne("indexes_by_a_value", "1");
        assertEquals(foo, indexesByAValue);

        Foo updatedFoo = new Foo(foo.index, 42, "an update");
        db.write(updatedFoo);

        // we updated the data, so won't find anything now with an "a" value of "1"
        assertTrue(db.findExactlyOne("indexes_by_a_value", "1") == null);

        Foo indexesByAValue42 = db.findExactlyOne("indexes_by_a_value", "42");
        assertEquals(indexesByAValue42, updatedFoo);

        Foo updatedFoo2 = new Foo(foo.index, 42, "an update, again, but not changing the a value this time");
        db.write(updatedFoo2);

        Foo indexesByAValue42_again = db.findExactlyOne("indexes_by_a_value", "42");
        assertEquals(indexesByAValue42_again, updatedFoo2);
    }

    @Test
    public void test_NegativeCase_NoIndex() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("test_NegativeCase_NoIndex");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);

        // negative case - no index yet
        var ex1 = assertThrows(DbException.class, () -> db.findExactlyOne("indexes_by_a_value", "1"));
        assertEquals(ex1.getMessage(), "There is no index registered on the database Db<Foo> with a name of \"indexes_by_a_value\"");
    }

    @Test
    public void testSearchUtility() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("testSearchUtility");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        db.registerIndex("indexes_by_a_value", x -> String.valueOf(x.getA()));

        // negative case - no data found by index "1"
        assertTrue(db.findExactlyOne("indexes_by_a_value", "1") == null);

        // same thing, but we specify what to return instead of null
        assertEquals(INSTANCE, db.findExactlyOne("indexes_by_a_value", "1", () -> INSTANCE));

        // negative case: what we specify to return instead of null throws an exception!
        var ex = assertThrows(DbException.class, () -> db.findExactlyOne("indexes_by_a_value", "1", () -> {
            throw new RuntimeException("Testing");
        }));
        assertEquals(ex.getMessage(), "java.lang.RuntimeException: Testing");

        Foo foo = db.write(new Foo(0, 1, "for testing"));

        // happy path - find something.
        Foo indexesByAValue = db.findExactlyOne("indexes_by_a_value", "1");
        assertEquals(foo, indexesByAValue);

        // this may look like the first Foo we added, but since I've set the index
        // to 0, it will create a nearly-identical piece of data in the database,
        // only differing in its index.  But, since our registered index is on a
        // field, "a", that might not be unique (as we have done here), then using
        // "findExactlyOne" will find more than one, and thus throw an exception.
        db.write(new Foo(0, 1, "for testing"));
        var ex2 = assertThrows(DbException.class, () -> db.findExactlyOne("indexes_by_a_value", "1"));
        assertEquals(ex2.getMessage(), "More than one item found when searching database Db<Foo> on index \"indexes_by_a_value\" with key 1");
    }

    /**
     * When the first thing we do is request data from an index
     * on a database, if no other reads have happened it will be
     * the first thing causing a load to happen.
     */
    @Test
    public void test_firstActionIsRequestingDataByIndex() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("dbengine2_test_firstActionIsRequestingDataByIndex");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        Foo writtenFoo = db.write(new Foo(0, 1, "a"));
        db.stop(10, 50);

        MyThread.sleep(50);

        var dbRestarted = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        dbRestarted.registerIndex("index", Foo::getB);
        Collection<Foo> indexedData = dbRestarted.getIndexedData("index", "a");
        assertEquals(new ArrayList<>(indexedData), List.of(writtenFoo));
    }


    /**
     * When the first thing we do is request data from an index
     * on a database, if no other reads have happened it will be
     * the first thing causing a load to happen.
     */
    @Test
    public void test_firstActionIsFindExactlyOne() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("dbengine2_test_firstActionIsFindExactlyOne");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        Foo writtenFoo = db.write(new Foo(0, 1, "a"));
        db.stop(10, 50);

        MyThread.sleep(50);

        var dbRestarted = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        dbRestarted.registerIndex("index", Foo::getB);
        Foo exactlyOne = dbRestarted.findExactlyOne("index", "a");
        assertEquals(exactlyOne, writtenFoo);
    }

    /**
     * For reference:
     * Results on the Windows Intel Core i5 4590 3.30 Ghz with 16Gb ram:
     *         int originalFooCount = 100;
     *         int loopCount = 10000;
     *         (a million updates)
     * 2026-06-06T18:29:28.782446Z	DEBUG	It took 1600 milliseconds to make the updates in memory
     * 2026-06-06T18:29:28.783445Z	DEBUG	It took 1601 milliseconds to finish writing everything to disk
     *
     * Result: a million in 1600 milliseconds is 625k updates per second
     */
    @Test
    public void test_Performance() throws IOException {
        int originalFooCount = 10;
        int loopCount = 10;

        // clear out the directory to start
        Path dbPathForTest = foosDirectory.resolve("test_Performance");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);

        // build a Context without testlogger - testlogger would impact perf here
        Context contextWithRegularLogger = buildTestingContextWithRegularLogger();
        final var db = new DbEngine2<>(dbPathForTest, contextWithRegularLogger, INSTANCE);
        MyThread.sleep(10);

        final var foos = new ArrayList<DbEngine2Tests.Foo>();

        // write the foos
        for (int i = 0; i < originalFooCount; i++) {
            final var newFoo = new DbEngine2Tests.Foo(0, i + 1, "original");
            foos.add(newFoo);
            db.write(newFoo);
        }

        db.databaseAppender.flush();

        // change the foos
        final var outerTimer = new StopwatchUtils().startTimer();
        final var innerTimer = new StopwatchUtils().startTimer();

        final var newFoos = new ArrayList<DbEngine2Tests.Foo>();
        for (var i = 1; i < loopCount; i++) {
            newFoos.clear();
                /*
                loop through the old foos and update them to new values,
                creating a new list in the process.  There should only
                ever be originalFooCount foos.
                 */
            for (var foo : foos) {
                final var newFoo = new DbEngine2Tests.Foo(foo.getIndex(), foo.getA() + 1, foo.getB() + "_updated");
                newFoos.add(newFoo);
                db.write(newFoo);
            }
        }

        db.databaseAppender.flush();

        logger.logDebug(() -> "It took " + innerTimer.stopTimer() + " milliseconds to make the updates in memory");
        db.stop(100, 50);
        logger.logDebug(() -> "It took " + outerTimer.stopTimer() + " milliseconds to finish writing everything to disk");

        MyThread.sleep(100);

        final var db1 = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        Collection<DbEngine2Tests.Foo> values = db1.values();
        assertTrue(newFoos.containsAll(values));
        db1.stop(100, 50);

        MyThread.sleep(FINISH_TIME);

        shutdownTestingContext(contextWithRegularLogger);
    }

    /**
     * Just a TDD introduction to this new idea, where each database CRUD action
     * causes an append to a file, and a followup process condenses it.
     * <br>
     * Notes: 50,000 writes in 43 milliseconds is 220,264 writes per second. Not bad.
     */
    @Test
    public void testGettingStarted() throws IOException, ParseException {
        int loopCount = 50;
        Path newPersistenceDirectory = foosDirectory.resolve("new_persistence");
        fileUtils.deleteDirectoryRecursivelyIfExists(newPersistenceDirectory);
        fileUtils.makeDirectory(newPersistenceDirectory);
        var dc = new DatabaseConsolidator(newPersistenceDirectory, context, fileUtils);
        var da = new DatabaseAppender(newPersistenceDirectory, context, fileUtils);
        var random = new java.util.Random();

        // this outer loop simulates "reality", that is, it simulates a user
        // causing lots of database updates/deletes, but we'll cap it
        // for this test.
        StopwatchUtils stopwatchUtils = new StopwatchUtils().startTimer();
        for (int i = 0; i < loopCount; i++) {
            var id = random.nextInt(1000);
            // 80% of the time, the operation will be an update
            DatabaseChangeAction operation = random.nextInt(100) < 80 ? UPDATE : DELETE;
            da.appendToDatabase(operation, new Foo(id, id, "this is foo " + id).serialize());
        }
        da.flush();
        long l = stopwatchUtils.stopTimer();
        System.out.println("Took this many millis to add all the data to disk: " + l);


        // consolidate the data into files
        dc.consolidate();
        MyThread.sleep(2000);

        // load the database and use a combination of the consolidated files
        // and the append-only files to recreate state in memory
        DbEngine2<Foo> fooDbImproved = new DbEngine2<>(newPersistenceDirectory, context, Foo.INSTANCE);
        fooDbImproved.registerIndex("a_index", x -> String.valueOf(x.getA()));

        fooDbImproved.loadData();
        Collection<Foo> values = fooDbImproved.values();
        assertTrue(values.size() > 10, "The size of Values was supposed to be greater than 10.  Actual value: " + values.size());

        fooDbImproved.write(new Foo(0, 12345, "The final countdown"));

        Foo returnedFoo = fooDbImproved.findExactlyOne("a_index", "12345");
        assertEquals(returnedFoo.getA(), 12345);
    }


    /**
     * Wide-ranging capabilities of the database
     */
    @Test
    public void test_GeneralCapability() throws IOException {
        // build a context with customized values to make testing easier.
        // Explanation: The files that are created with the new appender/consolidator
        // only split up files at large values, like 100k lines.  Here, we'll create
        // a Constants class with values much smaller, so we can verify processing
        // without having to create huge files.
        var properties = new Properties();
        properties.setProperty("MAX_DATABASE_APPEND_COUNT", "5");
        properties.setProperty("MAX_DATABASE_CONSOLIDATED_FILE_LINES", "5");
        properties.setProperty("DB_DIRECTORY","out/simple_db_for_engine2_tests");
        var customContext = TestFramework.buildTestingContext("test_GeneralCapability", properties);
        Path dbPathForTest = foosDirectory.resolve("test_GeneralCapability");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        MyThread.sleep(FINISH_TIME);

        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);
        MyThread.sleep(FINISH_TIME);

        for (int i = 0; i < 3; i++) {

            int finalI = i;
            logger.logDebug(() -> "DbEngine2 general capability, round " + finalI);
            final var foos = range(1, 40).mapToObj(x -> new Foo(0, x, "abc" + x)).toList();

            // make some files on disk
            for (var foo : foos) {
                db.write(foo);
            }

            MyThread.sleep(300);

            // check that the files are now there.
            Path foundFile = dbPathForTest.resolve("currentAppendLog");
            assertTrue(Files.exists(foundFile), "should find file at " + foundFile);

            MyThread.sleep(FINISH_TIME);

            assertEqualsDisregardOrder(
                    db.values().stream().map(Foo::toString).toList(),
                    foos.stream().map(Foo::toString).toList());

            // change those files
            final var updatedFoos = new ArrayList<Foo>();
            for (var foo : db.values().stream().toList()) {
                final var newFoo = new Foo(foo.index, foo.a + 1, foo.b + "_updated");
                updatedFoos.add(newFoo);
                db.write(newFoo);
            }

            MyThread.sleep(300);

            assertEqualsDisregardOrder(
                    db.values().stream().map(Foo::toString).toList(),
                    updatedFoos.stream().map(Foo::toString).toList());

            // delete the files
            for (var foo : foos) {
                db.delete(foo);
            }

            // check that the files are all gone
            assertTrue(db.values().isEmpty());
        }
        // give the action queue time to save files to disk
        // then shut down.
        db.stop();
        MyThread.sleep(FINISH_TIME);
        TestFramework.shutdownTestingContext(customContext);
    }


    /**
     * This test examines the behavior when a user creates an
     * instance of {@link DbEngine2} pointing at the directory
     * of data that was previously for {@link Db}.
     * <br>
     * In that case, it will convert the data to exclusively
     * work with the new database format.
     */
    @Test
    public void test_ConvertingDatabase_Db_To_DbEngine2() throws IOException {
        // build a context with customized values to make testing easier.
        // Explanation: The files that are created with the new appender/consolidator
        // only split up files at large values, like 100k lines.  Here, we'll create
        // a Constants class with values much smaller, so we can verify processing
        // without having to create huge files.
        var properties = new Properties();
        properties.setProperty("MAX_DATABASE_APPEND_COUNT", "5");
        properties.setProperty("MAX_DATABASE_CONSOLIDATED_FILE_LINES", "5");
        properties.setProperty("DB_DIRECTORY","out/simple_db_for_engine2_tests");
        String directoryName = "test_ConvertingDatabase_Db_To_DbEngine2";
        var customContext = TestFramework.buildTestingContext(directoryName, properties);

        // arrange
        Path newPersistenceDirectory = Path.of(customContext.getConstants().dbDirectory).resolve(directoryName);
        fileUtils.deleteDirectoryRecursivelyIfExists(newPersistenceDirectory);

        // create database of first type
        Db<Foo> db1 = customContext.getDb(directoryName, INSTANCE);

        // add some data
        List<Foo> foos = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            Foo data = db1.write(new Foo(0, i, "a" + i));
            foos.add(data);
            MyThread.sleep(5);
        }

        // stop the database
        db1.stop(10, 50);

        // create DbEngine2 database type, pointing at old directory
        DbEngine2<Foo> db2 = customContext.getDb2(directoryName, INSTANCE);
        List<Foo> foos2 = new ArrayList<>(db2.values().stream().toList());

        // assertions
        foos.sort(Comparator.comparingLong(Foo::getIndex));
        foos2.sort(Comparator.comparingLong(Foo::getIndex));
        assertEquals(foos2.toString(), foos.toString());
        long countOfOldFiles = Files.list(newPersistenceDirectory).filter(x -> x.getFileName().endsWith(".ddps")).count();
        assertEquals(countOfOldFiles, 0L);

        // stop new database
        db2.stop(10, 50);

        // restart new database
        DbEngine2<Foo> db2Restarted = customContext.getDb2(directoryName, INSTANCE);
        List<Foo> listRestarted = new ArrayList<>(db2Restarted.values().stream().toList());

        // assertions
        foos.sort(Comparator.comparingLong(Foo::getIndex));
        listRestarted.sort(Comparator.comparingLong(Foo::getIndex));
        assertEquals(listRestarted.toString(), foos.toString());
        List<String> newDirectoryFiles = new ArrayList<>(
                Files.walk(newPersistenceDirectory)
                        .filter(x -> !x.getFileName().toString().contains(".checksum"))
                        .map(x -> x.getFileName().toString())
                        .toList());
        newDirectoryFiles.sort(Comparator.naturalOrder());
        assertEquals(newDirectoryFiles.toString(), "[11_to_15, 16_to_20, 1_to_5, 21_to_25, 26_to_30, 31_to_35, 36_to_40, 41_to_45, 46_to_50, 6_to_10, append_logs, consolidated_data, currentAppendLog, test_ConvertingDatabase_Db_To_DbEngine2]");

        TestFramework.shutdownTestingContext(customContext);
    }

    @Test
    public void test_EdgeCase_RegisteringIndexTooLate() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("test_EdgeCase_RegisteringIndexTooLate");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);
        db.write(new Foo(0, 1, "a"));
        var ex = assertThrows(DbException.class, () -> db.registerIndex("index_too_late", x -> x.b));
        assertEquals(ex.getMessage(), "This method must be run before the database loads data from disk.  Typically, it should be run immediately after the database is created.  See this method's documentation");
    }

    /**
     * There is a lock surrounding the method to save off
     * the current append-only log to a new file, so that
     * we can avoid worrying about race conditions.  However,
     * it is difficult to test the situation of getting into
     * the inner method and finding we can skip the code.
     * <br>
     * A new method, {@link DatabaseAppender#saveOffWrapped(int, int)}
     * was added just to make testing easier.
     */
    @Test
    public void test_EdgeCase_PreventSaveOff() throws IOException {
        var da = new DatabaseAppender(Path.of("out/test_EdgeCase_PreventSaveOff"), context, fileUtils);
        assertEquals(da.saveOffWrapped(99, 100), "");
    }

    /**
     * Because we are writing an unexpected file to the append_logs directory,
     * the consolidation process will fail to convert it to a date, and an exception
     * will bubble to the top.
     */
    @Test
    public void test_LoadingData_NegativeCase() throws IOException {
        Path path = Path.of("out/test_LoadingData_NegativeCase/");
        DbEngine2<Foo> fooDbEngine2 = new DbEngine2<>(path, context, INSTANCE);
        Files.writeString(path.resolve("append_logs/foofoo"), "THIS IS A NEGATIVE TEST");

        var ex = assertThrows(DbException.class, () -> fooDbEngine2.loadData());

        assertTrue(ex.getMessage().contains("Failed to load data from disk for database with path"));
    }

    /**
     * If multiple threads are trying to load the data at once, only one
     * will get in.
     */
    @Test
    public void test_LoadingData_MultipleThreads() throws ExecutionException, InterruptedException, IOException {
        // instantiate a database, give it data, then shutdown the database
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, true);
        Path path = Path.of("out/test_LoadingData_MultipleThreads/");
        fileUtils.deleteDirectoryRecursivelyIfExists(path);
        DbEngine2<Foo> originalDb = new DbEngine2<>(path, context, INSTANCE);
        originalDb.write(new Foo(0, 42, "alice"));
        originalDb.write(new Foo(0, 43, "bob"));
        originalDb.write(new Foo(0, 44, "carol"));
        originalDb.stop();

        // start the same database again, and make sure we load data properly.
        // then start up multiple threads to load the data concurrently (an edge scenario)
        DbEngine2<Foo> db = new DbEngine2<>(path, context, INSTANCE);

        ExecutorService executorService = context.getExecutorService();
        var racers = new ArrayList<Future<?>>();
        racers.add(executorService.submit(db::loadData));
        racers.add(executorService.submit(db::loadData));
        racers.add(executorService.submit(db::loadData));
        racers.add(executorService.submit(db::loadData));
        // wait here until all threads are finished.
        for (var racer : racers) {
            racer.get();
        }

        // assert that the resulting values are as expected
        assertEqualsDisregardOrder(db.values().stream().map(Foo::getB).toList(), List.of("alice", "bob", "carol"));
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, false);
    }

    /**
     * If the data doesn't properly deserialize, an exception is thrown
     */
    @Test
    public void test_readAndDeserialize_NegativeCase() throws IOException {
        // instantiate a database, give it data, then shutdown the database
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, true);
        Path path = Path.of("out/test_readAndDeserialize_NegativeCase/");
        fileUtils.deleteDirectoryRecursivelyIfExists(path);
        DbEngine2<Foo> db = new DbEngine2<>(path, context, INSTANCE);

        var ex = assertThrows(DbException.class, () -> db.readAndDeserialize("THIS IS INVALID DATA", "myfile"));

        assertEquals(ex.getMessage(), "Failed to deserialize THIS IS INVALID DATA in file named \"myfile\". Caused by: java.lang.NumberFormatException: For input string: \"THIS IS INVALID DATA\"");
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, false);
    }


    /**
     * If the DbData type for this database lacks a serializer, an
     * exception must be thrown.
     */
    @Test
    public void test_readAndDeserialize_NegativeCase_LackingSerializer() throws IOException {
        // instantiate a database, give it data, then shutdown the database
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, true);
        Path path = Path.of("out/test_readAndDeserialize_NegativeCase_LackingSerializer/");
        fileUtils.deleteDirectoryRecursivelyIfExists(path);
        DbEngine2<Fubar3> db = new DbEngine2<>(path, context, new Fubar3(0, 0, ""));

        var ex = assertThrows(DbException.class, () -> db.readAndDeserialize("THIS IS INVALID DATA", "myfile"));

        assertEquals(ex.getMessage(), "Failed to deserialize THIS IS INVALID DATA in file named \"myfile\". Caused by: com.renomad.minum.utils.InvariantException: deserialization of Fubar{index=0, a=0, b=''} resulted in a null value. Was the serialization method implemented properly?");
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, false);
    }

    /**
     * If the data doesn't properly deserialize, an exception is thrown. This
     * scenario is where we have invalid data in the database and tell the
     * database to load its data.
     */
    @Test
    public void test_Initialize_readAndDeserialize_NegativeCase() throws IOException {
        // instantiate a database, give it data, then shutdown the database
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, true);
        Path path = Path.of("out/test_Initialize_readAndDeserialize_NegativeCase/");
        fileUtils.deleteDirectoryRecursivelyIfExists(path);
        DbEngine2<Foo> db = new DbEngine2<>(path, context, INSTANCE);

        // add some bad data - really and truly, the bad data is the fact that
        // 1_to_10 is a directory rather than a text file.
        fileUtils.makeDirectory(path.resolve("consolidated_data/1_to_10/"));

        // now ask the database to load, expecting failure
        var ex = assertThrows(DbException.class, () -> db.loadData());

        assertTrue(ex.getMessage().contains("Failed to load data from disk for database with path"));
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, false);
    }

    /**
     * If the data is already loaded, then the loadData method
     * will not need to be run.
     * The question is, how do we know whether it was run or not?
     * One way to tell: if there is no data to load, there will be a log
     * statement mentioning "adding nothing to the data". If we don't see
     * that log statement, it means we skipped loadDataFromDisk() successfully.
     */
    @Test
    public void test_LoadData_NoNeed() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("test_LoadData_NoNeed");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        final var db = new DbEngine2<>(dbPathForTest, context, DbTests.Foo.INSTANCE);
        db.hasLoadedData = true;

        db.loadData();

        assertThrows(TestLoggerException.class,
                () -> logger.doesMessageExist("Loading data from disk for dbEngine2"));
    }

    /**
     * If the file to be analyzed as a consolidated file doesn't match
     * expectations, an exception gets thrown.
     */
    @Test
    public void test_parseConsolidatedFileName_NegativeCase() {
        // completely missing the format
        var ex = assertThrows(DbException.class, () -> DbEngine2.parseConsolidatedFileName("AN INVALID FILENAME"));
        assertEquals(ex.getMessage(), "Consolidated filename was invalid: AN INVALID FILENAME");

        // lacks a digit at the beginning
        var ex2 = assertThrows(NumberFormatException.class, () -> DbEngine2.parseConsolidatedFileName("a_to_10"));
        assertEquals(ex2.getMessage(), "Error at index 0 in: \"a\"");
    }

    /**
     * If an exception takes place in the consolidation after calling the
     * deleteFromDisk method, it will end up being caught and logged down in the consolidation method.
     */
    @Test
    public void test_FailureDuringConsolidation() throws IOException {
        var properties = new Properties();
        properties.setProperty("MAX_DATABASE_APPEND_COUNT", "1");
        properties.setProperty("MAX_DATABASE_CONSOLIDATED_FILE_LINES", "1");
        var customContext = TestFramework.buildTestingContext("test_FailureDuringConsolidation", properties);

        // instantiate a database, give it data, then shutdown the database
        TestLogger logger1 = (TestLogger)customContext.getLogger();
        logger1.getActiveLogLevels().put(LoggingLevel.TRACE, true);
        Path path = Path.of("out/test_FailureDuringConsolidation/");
        fileUtils.deleteDirectoryRecursivelyIfExists(path);
        DbEngine2<Foo> db = new DbEngine2<>(path, customContext, INSTANCE);

        // now ask the database to load, expecting failure
        Foo foo = new Foo(0, 1, "a");
        db.write(foo);

        // add some bad data in the right place and time
        Files.writeString(path.resolve("append_logs/foofoo"), "BROKEN DATA");

        db.delete(foo);

        assertTrue(logger1.doesMessageExist("Error during consolidation: java.time.format.DateTimeParseException: Text 'foofoo' could not be parsed at index 0"));
        TestFramework.shutdownTestingContext(customContext);
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, false);
    }

    /**
     * The {@link DbEngine2} constructor can throw an exception because
     * when it starts, it initializes the {@link DatabaseAppender} which
     * can throw an exception, because it starts with doing some file operations.
     * <br>
     * Here, we will try to get things into a state so an exception will
     * be thrown.
     */
    @Test
    public void test_FailureDuringInstantiation() throws IOException {
        // instantiate a database, give it data, then shutdown the database
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, true);
        Path path = Path.of("out/test_FailureDuringInstantiation/");
        fileUtils.deleteDirectoryRecursivelyIfExists(path);

        // now, if there is a file, "currentAppendLog", that is not
        // actually a file but is actually a directory, that should
        // cause an exception to be thrown.
        fileUtils.makeDirectory(path.resolve("currentAppendLog"));

        // Mac and Windows treat this situation differently.
        // Windows throws an AccessDeniedException, which is a descendant of the IOException class.
        // Mac throws an IOException.
        //
        // Thus, we will need to use a different technique to test this.
        try {
            new DbEngine2<>(path, context, INSTANCE);
            throw new RuntimeException("Test failed - should not arrive here");
        } catch (Exception ex) {
            // test passes if we arrive here
            assertTrue(!ex.getMessage().isEmpty(), "Error message will not be empty, but will vary between operating systems");
        }
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, false);
    }

    /**
     * When DbEngine2 tries to delete, if any exceptions take place further down
     * it will log the error and fail to write to disk. Obviously that's not a
     * great outcome - it means the memory change will exist but not the disk change.
     */
    @Test
    public void test_FailureDuringDelete() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("test_FailureDuringDelete");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);
        db.databaseAppender.bufferedWriter = new BrokenBufferedWriter(new BrokenWriter());
        db.hasLoadedData = true;
        db.index = new AtomicLong(1);

        var ex = assertThrows(DbException.class, () -> db.delete(new Foo(0, 1, "a")));

        assertEquals(ex.getMessage(), "failed to delete data Foo{index=0, a=1, b='a'}");
    }

    /**
     * When DbEngine2 tries to write to disk, if any exceptions take place further down
     * it will log the error and fail to write to disk. Obviously that's not a
     * great outcome - it means the memory change will exist but not the disk change.
     */
    @Test
    public void test_FailureDuringWrite() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("test_FailureDuringWrite");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);
        db.databaseAppender.bufferedWriter = new BrokenBufferedWriter(new BrokenWriter());
        db.hasLoadedData = true;
        db.index = new AtomicLong(1);

        var ex = assertThrows(DbException.class, () -> db.write(new Foo(0, 1, "a")));

        assertEquals(ex.getMessage(), "failed to write data Foo{index=1, a=1, b='a'}");
    }

    /**
     * If the thread enters this method and is prevented from running its code
     * because of failing the predicate at the beginning, then the appendCount
     * will remain unchanged after this method returns.
     */
    @Test
    public void test_ConsolidateInnerCode() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("test_ConsolidateInnerCode");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);
        db.appendCount.set(1);
        db.maxLinesPerAppendFile = 2;
        db.consolidationIsRunning = true;

        // act
        db.consolidateInnerCode();

        // assert
        assertEquals(db.appendCount.get(), 1);

        // adjust, but we still won't make it through because not enough append count
        db.appendCount.set(2);

        // act
        db.consolidateInnerCode();

        // assert
        assertEquals(db.appendCount.get(), 2);

        // adjust high enough to go through, but since consolidation is running, we won't.
        db.appendCount.set(3);

        // act
        db.consolidateInnerCode();

        // assert
        assertEquals(db.appendCount.get(), 3);

        // adjust so the consolidation is not running but we're not high enough in append count
        db.consolidationIsRunning = false;
        db.appendCount.set(2);

        // act
        db.consolidateInnerCode();

        // assert
        assertEquals(db.appendCount.get(), 2);

        // adjust append count to be high enough
        db.consolidationIsRunning = false;
        db.appendCount.set(3);

        // act
        db.consolidateInnerCode();

        // assert
        assertEquals(db.appendCount.get(), 0);
    }

    /**
     * If the thread enters this method and is prevented from running its code
     * because of failing the predicate at the beginning, then the appendCount
     * will remain unchanged after this method returns.
     */
    @Test
    public void test_ConsolidateIfNecessary() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("test_ConsolidateIfNecessary");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);
        db.appendCount.set(1);
        db.maxLinesPerAppendFile = 2;
        db.consolidationIsRunning = true;

        // act
        assertFalse(db.consolidateIfNecessary());

        // adjust, but we still won't make it through because not enough append count
        db.appendCount.set(2);

        assertFalse(db.consolidateIfNecessary());

        // adjust high enough to go through, but since consolidation is running, we won't.
        db.appendCount.set(3);

        assertFalse(db.consolidateIfNecessary());

        // adjust so the consolidation is not running but we're not high enough in append count
        db.consolidationIsRunning = false;
        db.appendCount.set(2);

        assertFalse(db.consolidateIfNecessary());

        // adjust append count to be high enough
        db.consolidationIsRunning = false;
        db.appendCount.set(3);

        assertTrue(db.consolidateIfNecessary());
    }

    /**
     * A basic negative case for the walk-and-load algorithm,
     * where the data in the consolidated data file is not
     * able to be deserialized.
     */
    @Test
    public void test_WalkAndLoad_NegativeCase() throws IOException {
        Path dbPathForTest = foosDirectory.resolve("test_WalkAndLoad_NegativeCase");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        fileUtils.makeDirectory(dbPathForTest.resolve("consolidated_data/1_to_100"));

        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);

        assertThrows(DbException.class, () -> db.walkAndLoad(dbPathForTest));
    }

    /**
     * When we consolidate, for each new file we will create a "checksum" string, a small value
     * that is unique for those bytes, and which will be tested at read-time.  If
     * the value is not identical, it means the data on disk has changed since writing,
     * which can only happen due to corruption.  If this happens, Minum will be
     * prevented from starting, with a clear alert message in the logs.  This is to
     * prevent data corruption from becoming endemic in the system.  It is vital to
     * keep backups of your data.  A failure at startup of this type may indicate the
     * underlying disk is starting to fail, which would necessitate a migration.
     */
    @Test
    public void testChecksums() throws IOException, ParseException {
        // create a database
        Path dbPathForTest = foosDirectory.resolve("test_checksum");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);

        // write some data to it
        var foo = new Foo(0, 0, "hello world");
        db.write(foo);

        // consolidate (which creates checksums for each consolidation file)
        db.databaseAppender.saveOffCurrentDataToReadyFolder();
        db.databaseConsolidator.consolidate();

        // shutdown the database
        db.stop();

        // behind the scenes, alter the consolidated file
        Files.writeString(dbPathForTest.resolve("consolidated_data/1_to_100000"), "1|0|hello+world__CORRUPTED___\n");

        // startup the database, have the database read that file, causing an exception to be thrown and halting the program
        AbstractDb<Foo> restartedDb2 = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);
        var ex = assertThrows(DbException.class, restartedDb2::loadData);
        assertTrue(ex.getCause().getMessage().contains("checksum"), "value was " + ex.getMessage());
    }

    /**
     * This test is very similar to {@link #testChecksums()} but it focuses on the
     * situation where the database is starting up and consolidating data from
     * the append logs, and only then finding that there is a corruption.  In the
     * other test, the failure happens when simply reading the consolidated data
     * into memory.  A focus of concern is to ensure that no data is lost - here,
     * we should see that even though the exception is thrown, the data that has
     * not yet been processed is still in the append_logs folder.
     */
    @Test
    public void testChecksums_FailureDuringRewrite() throws IOException, ParseException {
        // create a database
        Path dbPathForTest = foosDirectory.resolve("test_checksum_failure_during_rewrite");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);

        // write some data to it
        var foo = new Foo(0, 0, "hello world");
        db.write(foo);

        // consolidate (which creates checksums for each consolidation file)
        db.databaseAppender.saveOffCurrentDataToReadyFolder();
        db.databaseConsolidator.consolidate();

        // write some more...
        // this will go through a different flow, since when the database starts
        // again it will try to consolidate this data.

        // write some data to it
        var foo2 = new Foo(0, 0, "hello world");
        db.write(foo2);

        db.databaseAppender.saveOffCurrentDataToReadyFolder();

        // shutdown the database
        db.stop();

        MyThread.sleep(10);

        // behind the scenes, alter the consolidated file
        Files.writeString(dbPathForTest.resolve("consolidated_data/1_to_100000"), "1|0|hello+world__CORRUPTED___\n");

        // startup the database, have the database read that file, causing an exception to be thrown and halting the program
        AbstractDb<Foo> restartedDb2 = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);
        var ex = assertThrows(DbException.class, restartedDb2::loadData);
        assertTrue(ex.getCause().getMessage().contains("checksum"), "value was " + StacktraceUtils.stackTraceToString(ex));
    }

    /**
     * If we load a database with consolidated files that don't have
     * accompanying checksum files, we'll just skip the checksum check.
     */
    @Test
    public void testChecksums_ChecksumsMissingAtLoad() throws IOException, ParseException {
        // create a database
        Path dbPathForTest = foosDirectory.resolve("test_checksum_with_checksum_file_missing");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);

        // write some data to it
        var foo = new Foo(0, 0, "hello world");
        db.write(foo);

        // consolidate (which creates checksums for each consolidation file)
        db.databaseAppender.saveOffCurrentDataToReadyFolder();
        db.databaseConsolidator.consolidate();

        // shutdown the database
        db.stop();

        // behind the scenes, alter the consolidated file
        Files.writeString(dbPathForTest.resolve("consolidated_data/1_to_100000"), "1|0|hello+world__CORRUPTED___\n");

        // but also, delete the checksum - so the corruption won't be noticed.
        Files.delete(dbPathForTest.resolve("consolidated_data/1_to_100000.checksum"));

        // startup the database, have the database read that file, causing an exception to be thrown and halting the program
        AbstractDb<Foo> restartedDb2 = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE);
        AbstractDb<Foo> fooAbstractDb = restartedDb2.loadData();
        assertEquals(fooAbstractDb.values().toString(), "[Foo{index=1, a=0, b='hello world__CORRUPTED___'}]");
    }

    /**
     * It is possible for an {@link IOException} to bubble up while
     * we are loading data, since it accesses the disk.  In that
     * case it will be wrapped in {@link DbException} and thrown.
     */
    @Test
    public void test_IOExceptionThrownWhileLoadingData() {
        // create a database
        var fakeFileUtils = new ThrowingFileUtils();

        assertThrows(DbException.class, () -> new DbEngine2<>(Path.of(""), context, Foo.INSTANCE, fakeFileUtils));
    }



    /**
     * If you need to run multiple statements without the possibility of
     * having other database change commands interfere, use the same lock
     * that wraps the underlying {@link DbEngine2#write(DbData)} and {@link DbEngine2#delete(DbData)}
     * This is possible by providing a getter to it, at {@link AbstractDb#getDbLock()}
     */
    @Test
    public void testMultipleStatements() throws IOException, ExecutionException, InterruptedException {
        // create a database
        Path dbPathForTest = foosDirectory.resolve("testMultipleStatements");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        DbEngine2<Foo> db = new DbEngine2<>(dbPathForTest, context, Foo.INSTANCE).loadData();

        logger.getActiveLogLevels().put(LoggingLevel.TRACE, true);
        Foo first = db.write(new Foo(0, 101, "MULTIPLE first"));

        var f1 = context.getExecutorService().submit(() -> db.write(new Foo(first.getIndex(), 333, "mixing in attempt")));
        var f2 = context.getExecutorService().submit(() -> db.write(new Foo(first.getIndex(), 444, "mixing in attempt")));
        var f3 = context.getExecutorService().submit(() -> db.write(new Foo(first.getIndex(), 666, "mixing in attempt")));
        var f4 = context.getExecutorService().submit(() -> runMultipleStatements(db, first, logger));
        var f5 = context.getExecutorService().submit(() -> db.write(new Foo(first.getIndex(), 777, "mixing in attempt")));
        var f6 = context.getExecutorService().submit(() -> db.write(new Foo(first.getIndex(), 888, "mixing in attempt")));
        var f7 = context.getExecutorService().submit(() -> db.write(new Foo(first.getIndex(), 999, "mixing in attempt")));

        f1.get();
        f2.get();
        f3.get();
        f4.get();
        f5.get();
        f6.get();
        f7.get();
        logger.getActiveLogLevels().put(LoggingLevel.TRACE, false);
    }

    /**
     * An example of code where various database change commands must be run together,
     * and must not allow any other changes to occur in the database while they run.
     */
    private static void runMultipleStatements(AbstractDb<Foo> db, Foo first, ILogger logger) {
        ReentrantLock dbLock = db.getDbLock();
        dbLock.lock();
        try {
            logger.logDebug(() -> "MULTIPLE STATEMENTS START ---------------");

            var second = db.write(new Foo(first.getIndex(), first.getA() + 1, "MULTIPLE second"));
            var third = db.write(new Foo(first.getIndex(), second.getA() + 1, "MULTIPLE third"));
            var fourth = db.write(new Foo(first.getIndex(), third.getA() + 1, "MULTIPLE fourth"));
            var fifth = db.write(new Foo(first.getIndex(), fourth.getA() + 1, "MULTIPLE alpha"));
            var sixth = db.write(new Foo(first.getIndex(), fifth.getA() + 1, "MULTIPLE beta"));
            int result = db.write(new Foo(first.getIndex(), sixth.getA() + 1, "MULTIPLE gamma")).getA();
            assertEquals(first.getA() + 6, result);
            logger.logDebug(() -> "MULTIPLE STATEMENTS END ==================");
        } finally {
            dbLock.unlock();
        }
    }

    @Test
    public void test_NegativeCase_MultipleDatabasesTargetingOneDirectory() throws IOException {
        // create a database
        Path dbPathForTest = foosDirectory.resolve("test_NegativeCase_MultipleDatabasesTargetingOneDirectory");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        new DbEngine2<>(dbPathForTest, context, DbEngine2Tests.Foo.INSTANCE).loadData();

        var ex = assertThrows(DbException.class, () -> new DbEngine2<>(dbPathForTest, context, DbEngine2Tests.Foo.INSTANCE).loadData());

        assertTrue(ex.getMessage().contains("Attempted to register more than one database to the same path:"),
                "Should get a message indicating there are multiple databases registered to one path.  Instead, got this: "+ ex.getMessage());
    }

    @Test
    public void test_MultiThreadedWriteAndDelete() throws IOException {

        Path dbPathForTest = foosDirectory.resolve("test_MultiThreadedWriteAndDelete");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        int outerLoopCount = 50;
        int innerLoopCount = 50;


        // The try-with-resources statement ensures all virtual threads finish before continuing
//        logger.getActiveLogLevels().put(LoggingLevel.TRACE, true);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int j = 0; j < outerLoopCount; j++) {
                for (int i = innerLoopCount * j; i < ((innerLoopCount * j) + innerLoopCount); i++) {
                    final int counter = i; // Must be effectively final to use inside the lambda

                    // Submits the task to a new virtual thread immediately
                    executor.submit(() -> {
                        var createdFoo = db.write(new Foo(0, counter, "for testing: " + counter));
                        db.write(new Foo(createdFoo.getIndex(), createdFoo.getA() + 1, "updated: " + createdFoo.getA() + 1));
                        db.delete(createdFoo);
                    });
                }
            }
        } // Execution blocks here until ALL submitted virtual threads are fully complete

        assertEquals(db.values().size(), 0);
        db.stop(100, 500);

//        logger.getActiveLogLevels().put(LoggingLevel.TRACE, false);
    }

    private static class BrokenBufferedWriter extends BufferedWriter {

        public BrokenBufferedWriter(Writer out) {
            super(out);
        }

        @Override
        public Writer append(char c) {
            throw new DbException("THIS IS BREAKAGE");
        }
    }

    private static class BrokenWriter extends Writer {

        @Override
        public void write(char[] cbuf, int off, int len) {
            throw new DbException("THIS IS BREAKAGE IN WRITER");
        }

        @Override
        public void flush() {

        }

        @Override
        public void close() {

        }
    }


    public static class Bar extends DbData<Bar> {

        private long index;
        private final UUID identifier;

        public Bar(long index, UUID identifier) {

            this.index = index;
            this.identifier = identifier;
        }

        public UUID getIdentifier() {
            return identifier;
        }

        @Override
        public String serialize() {
            return serializeHelper(index, identifier);
        }

        @Override
        public Bar deserialize(String serializedText) {
            final var tokens =  deserializeHelper(serializedText);
            return new Bar(
                    Integer.parseInt(tokens.get(0)),
                    UUID.fromString(tokens.get(1)));
        }

        @Override
        public long getIndex() {
            return this.index;
        }

        @Override
        public void setIndex(long index) {
            this.index = index;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            Bar bar = (Bar) o;
            return index == bar.index && Objects.equals(identifier, bar.identifier);
        }

        @Override
        public int hashCode() {
            return Objects.hash(index, identifier);
        }

        @Override
        public String toString() {
            return "Bar{" +
                    "index=" + index +
                    ", identifier=" + identifier +
                    '}';
        }
    }

    public static class Foo extends DbData<Foo> implements Comparable<Foo> {

        private long index;
        private final int a;
        private final String b;

        public Foo(long index, int a, String b) {
            this.index = index;
            this.a = a;
            this.b = b;
        }

        static final Foo INSTANCE = new Foo(0,0,"");

        public int getA() {
            return a;
        }

        public String getB() {
            return b;
        }

        @Override
        public String serialize() {
            return serializeHelper(index, a, b);
        }

        @Override
        public Foo deserialize(String serializedText) {
            final var tokens =  deserializeHelper(serializedText);
            return new Foo(
                    Integer.parseInt(tokens.get(0)),
                    Integer.parseInt(tokens.get(1)),
                    tokens.get(2)
                    );
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            Foo foo = (Foo) o;
            return index == foo.index && a == foo.a && Objects.equals(b, foo.b);
        }

        @Override
        public int hashCode() {
            return Objects.hash(index, a, b);
        }

        @Override
        public long getIndex() {
            return index;
        }

        @Override
        public void setIndex(long index) {
            this.index = index;
        }

        // implementing comparator just so we can assertEqualsDisregardOrder on a collection of these
        @Override
        public int compareTo(Foo o) {
            return Long.compare( o.getIndex() , this.getIndex() );
        }

        @Override
        public String toString() {
            return "Foo{" +
                    "index=" + index +
                    ", a=" + a +
                    ", b='" + b + '\'' +
                    '}';
        }
    }

    static class Fubar2 extends DbData<Fubar3> {

        private long index;
        private final int a;
        private final String b;

        @Override
        public String toString() {
            return "Fubar{" +
                    "index=" + index +
                    ", a=" + a +
                    ", b='" + b + '\'' +
                    '}';
        }

        public Fubar2(long index, int a, String b) {
            this.index = index;
            this.a = a;
            this.b = b;
        }

        @Override
        public String serialize() {
            return null;
        }

        @Override
        public Fubar3 deserialize(String serializedText) {
            return null;
        }

        @Override
        public long getIndex() {
            return index;
        }

        @Override
        public void setIndex(long index) {
            this.index = index;
        }

    }

    static class Fubar3 extends DbData<Fubar3> {

        private long index;
        private final int a;
        private final String b;

        @Override
        public String toString() {
            return "Fubar{" +
                    "index=" + index +
                    ", a=" + a +
                    ", b='" + b + '\'' +
                    '}';
        }

        public Fubar3(long index, int a, String b) {
            this.index = index;
            this.a = a;
            this.b = b;
        }

        @Override
        public String serialize() {
            return "";
        }

        @Override
        public Fubar3 deserialize(String serializedText) {
            return null;
        }

        @Override
        public long getIndex() {
            return index;
        }

        @Override
        public void setIndex(long index) {
            this.index = index;
        }

    }

    private Context buildTestingContextWithRegularLogger() {
        var constants = new Constants();
        var executorService = Executors.newVirtualThreadPerTaskExecutor();
        var logger = new Logger(constants, executorService, "db_perf_testing");

        return new Context(executorService, constants, logger);
    }

    /**
     * This is a test of the database when it gets larger, like a couple
     * million entries.  This method is not a test, it is a laboratory for
     * seeing what happens when we add millions of files to the
     * disk, around several hundred megabytes worth, so it is not
     * a test that is typically run.
     * Results on the Windows Intel Core i5 4590 3.30 Ghz with 16Gb ram:
     * Input:
     *         int outerLoopCount = 5000;
     *         int innerLoopCount = 1000;
     *         (5,000,000 data entries)
     * total testing time: 38 seconds
     *
     * For single threaded:
     * Time to write database: 12,215 milliseconds (5 million / 15 seconds is 410k writes per second)
     * Time to load database: 10,456 milliseconds (5 million / 11 seconds is 400k reads per second)
     * Time to load database on second start: 9,913 milliseconds (5 million / 10 seconds is 500k reads per second)
     *
     * For multi-threaded:
     * Time to write database: 52,450 milliseconds (5 million / 53 seconds is 94,339 writes per second)
     * (loading is effectively the same as single-thread)
     */
    @Ignore("This is a lab, not a test")
    public void test_LargeDatabasePerformance() throws IOException {
//        logger.getActiveLogLevels().put(LoggingLevel.TRACE, true);
        Path dbPathForTest = foosDirectory.resolve("test_large_database");
        fileUtils.deleteDirectoryRecursivelyIfExists(dbPathForTest);
        var db = new DbEngine2<>(dbPathForTest, context, INSTANCE);
        int outerLoopCount = 5000;
        int innerLoopCount = 1000;

        {
            var timer = new StopwatchUtils().startTimer();

            // THIS SECTION IS MULTI-THREADED
//            // The try-with-resources statement ensures all virtual threads finish before continuing
//            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
//                for (int j = 0; j < outerLoopCount; j++) {
//                    for (int i = innerLoopCount * j; i < ((innerLoopCount * j) + innerLoopCount); i++) {
//                        final int index = i; // Must be effectively final to use inside the lambda
//
//                        // Submits the task to a new virtual thread immediately
//                        executor.submit(() -> db.write(new Foo(0, index, "for testing: " + index)));
//                    }
//                }
//            } // Execution blocks here until ALL submitted virtual threads are fully complete

            // THIS SECTION IS SINGLE-THREADED
            for (int j = 0; j < outerLoopCount; j++) {
                for (int i = innerLoopCount * j; i < ((innerLoopCount * j) + innerLoopCount); i++) {
                    db.write(new Foo(0, i, "for testing: " + i));
                }
            }

            db.stop(100, 500);
            System.out.println("Time to write database " + timer.stopTimer());
        }

        logger.logDebug(() -> "Allow time for the operating system to clean up");
        MyThread.sleep(1000);

        {
            var db2 = new DbEngine2<>(dbPathForTest, context, INSTANCE);
            db2.registerIndex("indexes_by_a_value", x -> String.valueOf(x.getA()));

            StopwatchUtils stopwatchUtils = new StopwatchUtils().startTimer();
            // find one random value, to check indexing speed
            Foo foundFoo = db2.findExactlyOne("indexes_by_a_value", "11502");
            long timeToLoadDatabase = stopwatchUtils.stopTimer();
            System.out.println("Time to load database: " + timeToLoadDatabase);
            assertEquals(foundFoo.getA(), 11502);
            MyThread.sleep(500);

            StopwatchUtils stopwatchUtils2 = new StopwatchUtils().startTimer();
            // check getting another random value, further along
            Foo foundFoo2 = db2.findExactlyOne("indexes_by_a_value", "60000");
            assertEquals(foundFoo2.getA(), 60000);
            long timeToFindData = stopwatchUtils2.stopTimer();
            System.out.println("Time to find data after loading: " + timeToFindData);
            db2.stop(100,50);
        }


        {
            var db3 = new DbEngine2<>(dbPathForTest, context, INSTANCE);
            db3.registerIndex("indexes_by_a_value", x -> String.valueOf(x.getA()));

            StopwatchUtils stopwatchUtils = new StopwatchUtils().startTimer();
            // find one random value, to check indexing speed
            Foo foundFoo = db3.findExactlyOne("indexes_by_a_value", "11502");
            long timeToLoadDatabase = stopwatchUtils.stopTimer();
            System.out.println("Time to load database: " + timeToLoadDatabase);
            assertEquals(foundFoo.getA(), 11502);
            MyThread.sleep(500);

            StopwatchUtils stopwatchUtils2 = new StopwatchUtils().startTimer();
            // check getting another random value, further along
            Foo foundFoo2 = db3.findExactlyOne("indexes_by_a_value", "60000");
            assertEquals(foundFoo2.getA(), 60000);
            long timeToFindData = stopwatchUtils2.stopTimer();
            System.out.println("Time to find data after loading: " + timeToFindData);
        }

        logger.getActiveLogLevels().put(LoggingLevel.TRACE, false);
    }

}
