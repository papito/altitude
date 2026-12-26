package altitude.core.integration

import com.typesafe.config.ConfigValueFactory

import altitude.core.Const
import altitude.core.transactions.SqlExplainer
import altitude.core.transactions.TransactionManager

/** Queries that go to a [[SqlExplainer]], which the test instance has none of */
trait ExplainedQueries extends IntegrationTestCore {

  /** Runs `f` with a transaction manager of its own over the test database, which explains what its transactions send */
  protected def withExplainingManager[A](explainer: SqlExplainer)(f: TransactionManager => A): A = {
    // A pool of its own, next to the test application's: kept small
    val config = testApp.config.withValue(Const.Conf.POSTGRES_POOL_SIZE, ConfigValueFactory.fromAnyRef(2))
    val manager = new TransactionManager(config, Some(explainer), () => testApp.settings.serverIfLoaded)
    try f(manager)
    finally manager.shutdown()
  }
}
