(ns beowulf.error-test
  (:require [beowulf.bootstrap :refer [APPLY EVAL *depth*]]
            [beowulf.core :as core]
            [beowulf.host :as host]
            [beowulf.interop :refer [INTEROP]]
            [beowulf.io :refer [SYSIN]]
            [beowulf.oblist :refer [*options* NIL oblist]]
            [beowulf.read :refer [READ]]
            [beowulf.reader.generate :refer [generate]]
            [clojure.test :refer [deftest is testing]])
  (:import [clojure.lang ExceptionInfo]))

(defn- failure [f]
  (try (f)
       (is false "Expected an ExceptionInfo to be thrown")
       (catch ExceptionInfo e e)))

(deftest reader-errors
  (let [data (ex-data (failure #(with-out-str (READ "("))))]
    (is (= [:parse :lisp "("] ((juxt :phase :type :source) data)))
    (is (not (contains? data :code))))
  (binding [*options* {:strict true}]
    (is (= [:simplify :strict :strict]
           ((juxt :phase :type :cause) (ex-data (failure #(READ "car[x]")))))))
  (let [e (failure #(generate [:iop "?"]))]
    (is (= [:iop "?"] (:fragment (ex-data e)))))
  (let [e (failure #(generate [:unknown]))]
    (is (= [:generate :beowulf [:unknown]]
           ((juxt :phase :type :generating) (ex-data e))))
    (is (instance? ExceptionInfo (ex-cause e)))))

(deftest input-errors
  (let [data (ex-data (failure #(READ 42)))]
    (is (= [:parse :beowulf 'READ '(42)]
           ((juxt :phase :type :function :args) data))))
  (let [e (failure #(SYSIN "fictional-missing.lsp"))]
    (is (= [:host :beowulf 'SYSIN "fictional-missing.lsp"]
           ((juxt :phase :type :function :filename) (ex-data e))))
    (is (some? (ex-cause e)))))

(deftest host-errors
  (is (= 'A1 (:code (ex-data (failure #(host/ERROR))))))
  (let [data (ex-data (failure #(host/RPLACD 'A 'B)))]
    (is (= [:host :lisp 'RPLACD '(A B) :bad-cell :rplacd]
           ((juxt :phase :type :function :args :cause :detail) data))))
  (binding [*options* {:strict true}]
    (is (= [:host :strict 'INTEROP :interop :strict]
           ((juxt :phase :type :function :cause :detail)
            (ex-data (failure #(INTEROP 'EXAMPLE NIL))))))
    (is (= [:eval :strict 'EVAL "X"]
           ((juxt :phase :type :function :expr)
            (ex-data (failure #(EVAL "X" NIL 0))))))))

(deftest interpreter-errors
  (with-redefs [oblist (atom NIL)]
    (SYSIN "resources/lisp1.5.lsp")
    (binding [*depth* 3]
      (is (= 7 (APPLY 'PLUS (READ "(3 4)") NIL)))
      (is (= 7 (APPLY 'PLUS (READ "(3 4)") NIL 5)))
      (is (= 3 *depth*)))
    (doseq [[source phase function code]
            [["UNBOUND" :eval 'EVAL 'A8]
             ["(UNKNOWN 1)" :apply 'UNKNOWN 'A2]
             ["(ERROR 'OOPS)" :lisp 'ERROR 'OOPS]
             ["(PAIR NIL '(A))" :lisp 'ERROR 'F2]
             ["(PAIR '(A) NIL)" :lisp 'ERROR 'F3]
             ["(DIVIDE 22 0)" :host 'QUOTIENT 'G1]
             ["(REMAINDER 1 0)" :host 'REMAINDER 'G1]]]
      (testing source
        (let [data (ex-data (failure #(EVAL (READ source))))]
          (is (= [phase :lisp function code]
                 ((juxt :phase :type :function :code) data)))
          (is (seq (:args data))))))
    (let [e (failure #(EVAL (READ "(QUOTIENT 1 0)")))]
      (is (instance? ArithmeticException (ex-cause e)))
      (is (= '(1 0) (:args (ex-data e)))))
    (let [e (failure #(EVAL (READ "(CAR 42)")))]
      (is (= [:host :lisp 'CAR '(42)]
             ((juxt :phase :type :function :args) (ex-data e))))
      (is (instance? ExceptionInfo (ex-cause e))))
    (let [expr (READ "(COND (NIL 1))")]
      (is (= NIL (EVAL expr)))
      (binding [*options* {:strict true}]
        (is (= 'A3 (:code (ex-data (failure #(EVAL expr))))))))
    (is (= 4 (EVAL (READ "(QUOTIENT 12 3)"))))))

(defn localfail [x]
  (throw (ex-info "local failure" {:cause (case x 1 :quit 2 :strict :parse-failure)
                                   :failure "foreign diagnostic"})))

(deftest interop-cannot-control-the-repl
  (with-redefs [oblist (atom NIL)]
    (binding [*ns* (the-ns 'beowulf.error-test)]
      (SYSIN "resources/lisp1.5.lsp")
      (doseq [[x cause] [[1 :quit] [2 :strict] [3 :parse-failure]]]
        (let [form (str "(INTEROP (QUOTE LOCALFAIL) (QUOTE (" x ")))")
              e (failure #(EVAL (READ form)))]
          (is (= cause (:cause (ex-data (ex-cause e)))))
          (is (nil? (:cause (ex-data e))))
          (is (= 'INTEROP (:function (ex-data e))))))
      (let [input "(INTEROP (QUOTE LOCALFAIL) (QUOTE (1)))\n(PLUS 3 4)\nSTOP\n"
            output (with-out-str (with-in-str input (core/-main "--testing")))]
        (is (re-find #"local failure" output))
        (is (re-find #">  7" output))
        (is (re-find #"Færwell!" output))))))
